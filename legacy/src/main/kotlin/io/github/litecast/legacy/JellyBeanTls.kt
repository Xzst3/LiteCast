/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.os.Build
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** API 16–19 support TLS 1.2 but leave it disabled on client sockets.
 * Retain the platform trust manager, host verifier, cipher policy and socket implementation. */
internal class JellyBeanTls(private val base: SSLSocketFactory) : SSLSocketFactory() {
    companion object {
        fun install() {
            if (Build.VERSION.SDK_INT >= 20) return
            val original = HttpsURLConnection.getDefaultSSLSocketFactory()
            if (original !is JellyBeanTls) HttpsURLConnection.setDefaultSSLSocketFactory(JellyBeanTls(original))
        }
    }
    private fun configure(s: Socket): Socket {
        if (s is SSLSocket && "TLSv1.2" in s.supportedProtocols && "TLSv1.2" !in s.enabledProtocols) {
            s.enabledProtocols = arrayOf("TLSv1.2")
        }
        return s
    }
    override fun getDefaultCipherSuites() = base.defaultCipherSuites
    override fun getSupportedCipherSuites() = base.supportedCipherSuites
    override fun createSocket() = configure(base.createSocket())
    override fun createSocket(s: Socket, host: String, port: Int, close: Boolean) =
        configure(base.createSocket(s, host, port, close))
    override fun createSocket(host: String, port: Int) = configure(base.createSocket(host, port))
    override fun createSocket(ip: InetAddress, port: Int) = configure(base.createSocket(ip, port))
    override fun createSocket(host: String, port: Int, local: InetAddress?, p: Int) =
        configure(base.createSocket(host, port, local, p))
    override fun createSocket(ip: InetAddress, port: Int, local: InetAddress?, p: Int) =
        configure(base.createSocket(ip, port, local, p))
}
