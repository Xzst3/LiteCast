/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.content.Context
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.litecast.dlna.*
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal data class Link(val name: String, val ip: Inet4Address)

internal fun selectLink(): Link? {
    // Do not bind the receiver to cellular data, VPN, or loopback.
    val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    for (ni in interfaces.sortedBy { it.name }) {
        if (!ni.name.matches(Regex("(eth|wlan|en|wifi|ra|tiwlan|usb|rndis|ncm)[a-zA-Z0-9_.-]*"))) continue
        if (!ni.isUp || ni.isLoopback || ni.isPointToPoint) continue
        val ip = ni.inetAddresses.toList().filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
        if (ip != null) return Link(ni.name, ip)
    }
    return null
}

/** NetworkInterface enumeration and both socket lifecycles stay on a single worker. */
internal class ReceiverEndpoint(
    private val context: Context,
    host: AvTransport.Host,
    private val status: (Link?, String, Boolean) -> Unit,
    private val metadataChanged: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val epoch = AtomicInteger()
    private val prefs = context.getSharedPreferences("receiver", Context.MODE_PRIVATE)
    private val id = prefs.getString("uuid", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("uuid", it).apply()
    }
    val name: String get() = prefs.getString("name", null) ?: "轻投"
    private val multicast = runCatching {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifi?.createMulticastLock("LiteCast.legacy")?.apply { setReferenceCounted(false); acquire() }
    }.getOrNull()
    @Volatile private var http: HttpServer? = null
    private var ssdp: SsdpServer? = null
    @Volatile private var closed = false
    private var retry = 0
    private val retryJob = Runnable { refresh() }
    private fun log(message: String) {
        // Request diagnostics can include signed URLs. Keep those off the system log.
        if (!message.contains("://") && !message.contains("MetaData")) Log.i("LiteCast", message.take(160))
    }

    val transport = AvTransport(host, object : AvTransport.Scheduler {
        override fun schedule(delayMs: Long, task: Runnable) { main.postDelayed(task, delayMs) }
        override fun cancel(task: Runnable) { main.removeCallbacks(task) }
    }, SystemClock::elapsedRealtime, ::log, ::changed)
    private val controller = RendererActions(
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager, transport, ::log
    )
    private fun changed() {
        http?.publish(Dlna.AV)
        main.post { if (!closed) metadataChanged() }
    }

    fun refresh() {
        if (closed) return
        main.removeCallbacks(retryJob)
        val ticket = epoch.incrementAndGet()
        worker.execute {
            if (ticket != epoch.get()) return@execute
            closeSockets()
            val link = runCatching { selectLink() }.getOrNull()
            if (link == null) {
                report(ticket, null, "等待无线或有线网络", false)
                return@execute
            }
            if (!prefs.getBoolean("dlna", true)) {
                report(ticket, link, "已关闭", false)
                return@execute
            }
            try {
                val server = try {
                    HttpServer(link.ip, 49595, id, { name }, BuildConfig.VERSION_NAME, controller, ::log)
                } catch (_: IOException) {
                    HttpServer(link.ip, 0, id, { name }, BuildConfig.VERSION_NAME, controller, ::log)
                }
                http = server
                val announcer = SsdpServer(link.ip, id, server.base() + "/description.xml", ::log)
                ssdp = announcer
                if (ticket != epoch.get()) { closeSockets(); return@execute }
                val failed = Runnable { report(ticket, link, "连接中断，正在恢复", false) }
                report(ticket, link, if (announcer.isListening) "已就绪" else "已就绪 · 主动广播", true)
                server.start(failed)
                announcer.start(failed)
            } catch (e: Exception) {
                closeSockets()
                report(ticket, link, "启动失败 · " + e.javaClass.simpleName, false)
                Log.w("LiteCast", "DLNA bind failed", e)
            }
        }
    }

    private fun report(ticket: Int, link: Link?, message: String, ready: Boolean) {
        main.post {
            if (closed || ticket != epoch.get()) return@post
            status(link, message, ready)
            main.removeCallbacks(retryJob)
            if (ready || link != null && !prefs.getBoolean("dlna", true)) retry = 0
            else {
                main.postDelayed(retryJob, 1000L shl retry.coerceAtMost(5))
                retry = (retry + 1).coerceAtMost(5)
            }
        }
    }

    private fun closeSockets() {
        ssdp?.close()
        ssdp = null
        http?.close()
        http = null
    }
    fun close() {
        closed = true
        epoch.incrementAndGet()
        main.removeCallbacks(retryJob)
        transport.onInactive()
        worker.execute { closeSockets() }
        worker.shutdown()
        runCatching { multicast?.takeIf { it.isHeld }?.release() }
    }
}
