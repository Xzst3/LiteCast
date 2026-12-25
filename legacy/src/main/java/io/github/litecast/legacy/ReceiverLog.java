/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy;

import android.app.Application;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Primary-dex diagnostics. Only pass controlled stage names and numeric fields.
 * No logcat, media contents, exception messages, request strings, PINs or device identifiers.
 * The writer and watchdog have their own loopers. No disk I/O on the decoder or main thread.
 */
public final class ReceiverLog {
    private ReceiverLog() {}
    private static final String LOG = "litecast_log.txt";
    private static final String PREV = "litecast_log.1.txt";
    private static final String OLDER = "litecast_log.2.txt";
    private static final String CRASH = "crash.txt";
    private static final String NATIVE = "native.txt";
    private static final String REPORT = "litecast_report.txt";
    private static final String TEMP = "report.tmp";
    private static final String[] SOURCES = { OLDER, PREV, LOG, CRASH, NATIVE };
    private static final String[] FILES = { OLDER, PREV, LOG, CRASH, NATIVE, REPORT, TEMP };
    private static final long LIMIT = 1024 * 1024;
    private static volatile File folder;
    private static Application app;
    private static Handler writer, watcher, main;
    private static long start;
    private static final AtomicInteger pending = new AtomicInteger();
    private static final AtomicInteger skipped = new AtomicInteger();
    private static volatile String storageError = "";
    private static volatile Runnable videoMonitor;
    private static volatile long lastAck;
    private static volatile boolean awaiting;
    private static long lastDump;
    private static volatile long lastMainDelay;
    private static boolean slow;
    private static volatile String header = "application initializing";
    private static final int PID = Process.myPid();

    static void init(Application context, long startTime) {
        app = context;
        start = startTime;
        main = new Handler(Looper.getMainLooper());
        HandlerThread files = new HandlerThread("LiteCast-logs", Process.THREAD_PRIORITY_BACKGROUND);
        HandlerThread watch = new HandlerThread("LiteCast-watch");
        files.start();
        watch.start();
        writer = new Handler(files.getLooper());
        watcher = new Handler(watch.getLooper());
        final Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                File dir = folder;
                if (dir == null) dir = chooseDir();
                String detail = stamp(System.currentTimeMillis(), SystemClock.uptimeMillis(), thread.getId())
                    + "FATAL uncaught " + header + "\n" + trace(error);
                try (FileOutputStream out = new FileOutputStream(new File(dir, CRASH))) {
                    out.write(detail.getBytes("UTF-8"));
                    out.getFD().sync();
                }
            } catch (Throwable ignored) {
                // Never replace the original crash.
            } finally {
                if (original != null) original.uncaughtException(thread, error);
                else Process.killProcess(PID);
            }
        });
        writer.post(() -> {
            try {
                folder = chooseDir();
                header = "version=" + app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName
                    + " android=" + Build.VERSION.RELEASE + " sdk=" + Build.VERSION.SDK_INT
                    + " abi=" + Build.CPU_ABI + " model=" + Build.MODEL
                    + " heapMiB=" + Runtime.getRuntime().maxMemory() / LIMIT;
            } catch (Exception e) { storageError = e.getClass().getSimpleName(); }
        });
        event("startup.attach");
        lastAck = start;
        watcher.post(tick);
    }

    private static File external() {
        try {
            File root = app.getExternalFilesDir(null);
            if (root != null) {
                File child = new File(root, "logs");
                if ((child.isDirectory() || child.mkdirs()) && child.canWrite()) return child;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static File local() {
        return new File(app.getFilesDir(), "logs");
    }

    private static File chooseDir() throws IOException {
        File dir = external();
        if (dir == null) dir = local();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
        return dir;
    }

    public static String nativePath() {
        File dir = folder;
        return dir == null ? null : new File(dir, NATIVE).getAbsolutePath();
    }

    private static String stamp(long wall, long uptime, long tid) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(new Date(wall))
            + " wallMs=" + wall + " +" + (uptime - start) + "ms pid=" + PID + " thread=" + tid + " ";
    }

    public static void event(String details) {
        if (writer == null) return;
        if (pending.incrementAndGet() > 192) {
            pending.decrementAndGet();
            skipped.incrementAndGet();
            return;
        }
        long wall = System.currentTimeMillis(), time = SystemClock.uptimeMillis();
        long tid = Thread.currentThread().getId();
        writer.post(() -> {
            try {
                File dir = folder;
                if (dir == null) folder = dir = chooseDir();
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
                File f = new File(dir, LOG);
                if (f.length() >= LIMIT) {
                    File prev = new File(dir, PREV), old = new File(dir, OLDER);
                    if (old.exists() && !old.delete()) throw new IOException();
                    if (prev.exists() && !prev.renameTo(old)) throw new IOException();
                    if (!f.renameTo(prev)) throw new IOException();
                }
                int missed = skipped.getAndSet(0);
                String prefix = stamp(wall, time, tid);
                String line = (f.length() == 0 || details.equals("startup.attach") ? prefix + header + "\n" : "")
                    + (missed > 0 ? prefix + "log.queue.skipped count=" + missed + "\n" : "")
                    + prefix + details + "\n";
                try (FileOutputStream out = new FileOutputStream(f, true)) {
                    out.write(line.getBytes("UTF-8"));
                }
                storageError = "";
            } catch (Exception e) {
                storageError = e.getClass().getSimpleName();
                if (folder != null && !folder.equals(local())) folder = local();
            } finally { pending.decrementAndGet(); }
        });
    }

    private static void frames(StringBuilder b, StackTraceElement[] stack, int max) {
        for (int i = 0; i < Math.min(stack.length, max); ++i)
            b.append("    at ").append(stack[i]).append('\n');
    }
    private static String trace(Throwable error) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; error != null && i < 6; ++i, error = error.getCause()) {
            b.append(i == 0 ? "" : "caused by ").append(error.getClass().getName()).append('\n');
            frames(b, error.getStackTrace(), 48);
        }
        return b.toString();
    }
    public static void problem(String stage, Throwable error) {
        event(stage + "\n" + trace(error));
    }

    public static void observe(Runnable probe) { videoMonitor = probe; }
    public static void forget(Runnable probe) { if (videoMonitor == probe) videoMonitor = null; }

    private static final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                long now = SystemClock.uptimeMillis();
                if (!awaiting) {
                    if (slow) {
                        event("main.recovered delayMs=" + lastMainDelay);
                        slow = false;
                    }
                    awaiting = true;
                    lastAck = now;
                    main.post(() -> {
                        lastMainDelay = SystemClock.uptimeMillis() - lastAck;
                        awaiting = false;
                    });
                } else if (now - lastAck >= 3000 && (!slow || now - lastDump >= 15000)) {
                    slow = true;
                    lastDump = now;
                    snapshot("main.unresponsive durationMs=" + (now - lastAck));
                }
                Runnable probe = videoMonitor;
                if (probe != null) probe.run();
            } catch (Exception e) { problem("watch.error", e); }
            finally { watcher.postDelayed(this, 1000); }
        }
    };

    public static void snapshot(String reason) {
        watcher.post(() -> {
            try {
                Runtime runtime = Runtime.getRuntime();
                StringBuilder b = new StringBuilder(reason);
                b.append(" usedKiB=").append((runtime.totalMemory() - runtime.freeMemory()) / 1024);
                for (Map.Entry<Thread, StackTraceElement[]> item : Thread.getAllStackTraces().entrySet()) {
                    Thread t = item.getKey();
                    String name = t.getName();
                    boolean named = t == Looper.getMainLooper().getThread() || name.startsWith("LiteCast-")
                            || name.startsWith("ExoPlayer:") || name.equals("usb-mdns");
                    if (!named) {
                        boolean ours = false;
                        for (StackTraceElement e : item.getValue()) {
                            if (e.getClassName().startsWith("io.github.")) { ours = true; break; }
                        }
                        if (!ours || b.length() > 30000) continue;
                    }
                    b.append("\n  thread=").append(t.getId()).append(" role=")
                        .append(named ? name : "receiver").append(" state=").append(t.getState()).append('\n');
                    frames(b, item.getValue(), 24);
                }
                event(b.toString());
            } catch (Exception e) { problem("snapshot.error", e); }
        });
    }

    public interface Result { void accept(String text); }
    public interface Task { String run() throws Exception; }

    public static void background(Task task, Result done) {
        writer.post(() -> {
            try {
                String result = task.run();
                main.post(() -> done.accept(result));
            } catch (Exception e) {
                String msg = "操作未完成 · " + e.getClass().getSimpleName();
                main.post(() -> done.accept(msg));
            }
        });
    }

    public static String describe() throws IOException {
        File dir = folder;
        if (dir == null) folder = dir = chooseDir();
        long size = 0;
        for (String name : FILES) size += new File(dir, name).length();
        return "日志目录（" + (size / 1024) + " KB）\n" + dir.getAbsolutePath()
            + (dir.equals(local()) ? "\n外部存储不可用，挂载后可再生成报告。" : "")
            + (storageError.isEmpty() ? "" : "\n写入异常 · " + storageError)
            + "\n\n自动记录启动、投屏、卡顿和异常堆栈。复现后生成报告，取出 litecast_report.txt 即可。"
            + "\n日志仅保存在本机。清理不影响设置、投屏名称或配对。";
    }

    // File operations are serialized with the writer. Copy by bounded chunks, even on tiny heaps.
    public static String report() throws IOException {
        File dest = external();
        if (dest == null) throw new IOException("External storage unavailable");
        File tmp = new File(dest, TEMP);
        File target = new File(dest, REPORT);
        byte[] chunk = new byte[16384];
        try {
            try (FileOutputStream output = new FileOutputStream(tmp)) {
                output.write(("LiteCast " + header + "\nGenerated " +
                    stamp(System.currentTimeMillis(), SystemClock.uptimeMillis(), Thread.currentThread().getId())
                    + "\nNative timestamps are Unix seconds. Other entries use local time and process uptime.\n").getBytes("UTF-8"));
                for (File dir : new File[]{ local(), dest }) {
                    for (String name : SOURCES) {
                        File part = new File(dir, name);
                        if (!part.isFile() || part.length() == 0) continue;
                        output.write(("\n------ " + (dir.equals(dest) ? "" : "fallback ") + name + " ------\n")
                            .getBytes("UTF-8"));
                        try (FileInputStream input = new FileInputStream(part)) {
                            long left = Math.min(part.length(), LIMIT + 256 * 1024);
                            while (left > 0) {
                                int count = input.read(chunk, 0, (int) Math.min(left, chunk.length));
                                if (count <= 0) break;
                                output.write(chunk, 0, count);
                                left -= count;
                            }
                        }
                    }
                }
            }
            if (!tmp.renameTo(target)) throw new IOException();
            return "已生成报告\n" + target.getAbsolutePath();
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    public static boolean clearLogs() {
        boolean ok = true;
        File shared = external();
        for (File dir : new File[]{ local(), shared }) {
            if (dir == null) { ok = false; continue; }
            for (String name : FILES) {
                File f = new File(dir, name);
                if (!f.isFile()) continue;
                try {
                    // The native bridge holds an O_APPEND descriptor even when the service is idle.
                    if (name.equals(NATIVE)) {
                        try (RandomAccessFile opened = new RandomAccessFile(f, "rw")) { opened.setLength(0); }
                    } else if (!f.delete()) ok = false;
                } catch (Exception e) { ok = false; }
            }
        }
        return ok;
    }
}
