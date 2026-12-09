package io.github.agy.app.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.github.agy.app.AgyApplication
import io.github.agy.app.auth.OAuthBridge
import io.github.agy.app.auth.OAuthLoginActivity
import io.github.agy.app.dataexport.DataExportProvider
import io.github.agy.app.dataexport.DataRoot
import io.github.agy.app.runtime.AgyRuntime
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * `io.github.agy.app/runtime` (method) and `io.github.agy.app/runtime/events`.
 *
 * Threading notes, each one learned the hard way:
 *  - `status` stats the whole rootfs on first call; must not run on the platform thread
 *  - `install` extracts ~100 MB; must not run on the platform thread
 *  - `acpSend` blocks when the pipe is full and must be sequenced after `start`
 */
class RuntimeBridge(
    private val activity: Activity,
    messenger: BinaryMessenger
) {
    private val runtime: AgyRuntime = AgyApplication.runtime
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(4)
    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val methodChannel = MethodChannel(messenger, METHOD_CHANNEL)
    private val eventChannel = EventChannel(messenger, EVENT_CHANNEL)

    fun attach() {
        methodChannel.setMethodCallHandler(::onMethodCall)
        eventChannel.setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                runtime.events.attach(events)
            }

            override fun onCancel(arguments: Any?) {
                runtime.events.detach()
            }
        })
        restoreSettings()
    }

    fun detach() {
        methodChannel.setMethodCallHandler(null)
        eventChannel.setStreamHandler(null)
        runtime.events.detach()
    }

    private fun restoreSettings() {
        runtime.apiKey = prefs.getString(KEY_API_KEY, null)
        val saved = prefs.getString(KEY_PROXY, null)
        runtime.proxyUrl = if (saved.isNullOrBlank()) detectProxy() else saved
        DataRoot.installPolicy(
            DataRoot.Policy(
                blockSensitive = prefs.getBoolean(KEY_BLOCK_SENSITIVE, true),
                writable = prefs.getBoolean(KEY_WRITABLE, true)
            )
        )
    }

    /**
     * A phone that reaches Google only through a local proxy needs HTTPS_PROXY
     * inside the guest. Probe the usual client ports once at startup instead of
     * making the user find the setting.
     */
    private fun detectProxy(): String? {
        val ports = intArrayOf(1280, 7890, 7891, 7893, 1080, 1081, 2080, 8888, 20171)
        for (port in ports) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 120)
                    return "http://127.0.0.1:" + port
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "status" -> executor.execute {
                val status = runtime.status()
                main.post { result.success(status.toMap()) }
            }

            "install" -> executor.execute {
                try {
                    val status = runtime.install()
                    main.post { result.success(status.toMap()) }
                } catch (e: Exception) {
                    main.post { result.error("INSTALL_FAILED", e.message, null) }
                }
            }

            "start" -> {
                val cwd = call.argument<String>("cwd")
                executor.execute {
                    val (ok, err) = runtime.start(cwd)
                    main.post {
                        if (ok) {
                            startService()
                            result.success(mapOf("ok" to true))
                        } else {
                            result.success(mapOf("ok" to false, "error" to err))
                        }
                    }
                }
            }

            "stop" -> executor.execute {
                runtime.stop()
                main.post { result.success(mapOf("ok" to true)) }
            }

            "agentRestart" -> executor.execute {
                val (ok, err) = runtime.agentRestart()
                main.post {
                    if (ok) result.success(mapOf("ok" to true))
                    else result.success(mapOf("ok" to false, "error" to err))
                }
            }

            "acpSend" -> {
                val line = call.argument<String>("line")
                if (line == null) {
                    result.error("BAD_ARGS", "line is required", null)
                    return
                }
                executor.execute {
                    val ok = runtime.send(line)
                    main.post { result.success(mapOf("ok" to ok)) }
                }
            }

            "openFolder" -> {
                val guestPath = call.argument<String>("guestPath") ?: "/root/workspace"
                executor.execute {
                    val ok = runtime.runCatchingOpen(guestPath)
                    main.post { result.success(mapOf("ok" to ok)) }
                }
            }

            "logs" -> {
                val limit = call.argument<Int>("limit") ?: 200
                executor.execute {
                    val items = runtime.logs.snapshot(limit).map { it.toMap() }
                    main.post { result.success(items) }
                }
            }

            "clearLogs" -> {
                runtime.logs.clear()
                result.success(mapOf("ok" to true))
            }

            "exportRoot" -> {
                val ok = DataExportProvider.openInFilesApp(runtime.rootfsDir(), activity)
                result.success(mapOf("ok" to ok))
            }

            "setPolicy" -> {
                val blockSensitive = call.argument<Boolean>("blockSensitive") ?: true
                val writable = call.argument<Boolean>("writable") ?: true
                prefs.edit()
                    .putBoolean(KEY_BLOCK_SENSITIVE, blockSensitive)
                    .putBoolean(KEY_WRITABLE, writable)
                    .apply()
                DataRoot.installPolicy(DataRoot.Policy(blockSensitive, writable))
                result.success(mapOf("ok" to true))
            }

            "getPolicy", "policy" -> {
                val p = DataRoot.currentPolicy()
                result.success(
                    mapOf("blockSensitive" to p.blockSensitive, "writable" to p.writable)
                )
            }

            "setWritable" -> {
                val writable = call.argument<Boolean>("writable") ?: true
                val cur = DataRoot.currentPolicy()
                prefs.edit().putBoolean(KEY_WRITABLE, writable).apply()
                DataRoot.installPolicy(cur.copy(writable = writable))
                result.success(mapOf("ok" to true))
            }

            "setApiKey", "apiKey" -> {
                val key = call.argument<String>("apiKey")
                prefs.edit().putString(KEY_API_KEY, key).apply()
                runtime.apiKey = key
                result.success(mapOf("ok" to true))
            }

            "setProxy" -> {
                val proxy = call.argument<String>("proxy")
                prefs.edit().putString(KEY_PROXY, proxy).apply()
                runtime.proxyUrl = proxy
                result.success(mapOf("ok" to true))
            }

            "authenticate" -> {
                val methodId = call.argument<String>("methodId") ?: "oauth-personal"
                authenticate(methodId, result)
            }

            else -> result.notImplemented()
        }
    }

    // ---------------------------------------------------------------- OAuth

    /**
     * agy refuses `oauth-personal` over ACP because it wants a terminal:
     * "No browser is available here... Run `agy acp --login`".
     *
     * So we do exactly what it asks: spawn `agy acp --login`, scrape the URL it
     * prints, hand the URL to OAuthLoginActivity, then write the returned
     * authorization code back to the child's stdin.
     */
    private fun authenticate(methodId: String, result: MethodChannel.Result) {
        if (methodId != "oauth-personal") {
            // api key / enterprise paths are handled by agy over ACP already
            val line = "{\"jsonrpc\":\"2.0\",\"id\":\"auth-1\",\"method\":\"authenticate\",\"params\":{\"methodId\":\"" + methodId + "\"}}"
            executor.execute {
                val ok = runtime.send(line)
                main.post { result.success(mapOf("ok" to ok)) }
            }
            return
        }

        executor.execute {
            var proc: Process? = null
            try {
                val rootfs = runtime.rootfsDir()
                if (!rootfs.isDirectory) {
                    main.post { result.error("AUTH_NO_ROOTFS", "rootfs not installed", null) }
                    return@execute
                }
                proc = startLoginProcess(rootfs)
                val pump = LinePump(proc.inputStream)

                val url = readUntilUrl(pump)
                if (url == null) {
                    main.post { result.error("AUTH_NO_URL", "agy did not print a login url", null) }
                    return@execute
                }

                val code = awaitUserCode(url)
                if (code == null) {
                    main.post { result.error("AUTH_CANCELLED", "login cancelled", null) }
                    return@execute
                }

                proc.outputStream.write((code + "\n").toByteArray())
                proc.outputStream.flush()

                val outcome = readLoginOutcome(pump)
                main.post {
                    if (outcome.ok) {
                        // token now exists inside the guest; restart so agy picks it up
                        runtime.agentRestart()
                        result.success(mapOf("ok" to true, "email" to outcome.detail))
                    } else {
                        result.error("AUTH_FAILED", outcome.detail, null)
                    }
                }
            } catch (e: Exception) {
                main.post { result.error("AUTH_FAILED", e.message ?: e.javaClass.simpleName, null) }
            } finally {
                try {
                    proc?.outputStream?.close()
                } catch (_: Exception) {
                }
                try {
                    proc?.destroy()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun startLoginProcess(rootfs: File): Process {
        val libDir = activity.applicationInfo.nativeLibraryDir
        val proot = File(libDir, "libproot.so")
        val loader = File(libDir, "libproot-loader.so")
        if (!proot.isFile) throw IllegalStateException("Missing proot binary in nativeLibraryDir")
        if (!loader.isFile) throw IllegalStateException("Missing proot loader in nativeLibraryDir")

        val tmp = File(activity.filesDir, "proot-tmp").apply { mkdirs() }
        val cmd = mutableListOf(
            proot.absolutePath, "-0", "--link2symlink",
            "-r", rootfs.absolutePath,
            "-b", "/proc", "-b", "/dev", "-b", "/sys", "-b", "/dev/pts",
            "-w", "/root",
            "/usr/local/bin/agy", "acp", "--login"
        )
        val pb = ProcessBuilder(cmd)
        pb.directory(activity.filesDir)
        pb.environment().apply {
            put("PROOT_LOADER", loader.absolutePath)
            put("PROOT_TMP_DIR", tmp.absolutePath)
            put("PROOT_NO_SECCOMP", "1")
            put("LD_LIBRARY_PATH", libDir)
            put("HOME", "/root")
            put("PATH", "/usr/local/bin:/usr/bin:/bin")
            put("TERM", "xterm-256color")
            put("LANG", "C.UTF-8")
            put("TMPDIR", "/tmp")
            runtime.proxyUrl?.takeIf { it.isNotBlank() }?.let {
                put("HTTPS_PROXY", it); put("HTTP_PROXY", it)
                put("https_proxy", it); put("http_proxy", it)
                put("ALL_PROXY", it)
            }
        }
        return pb.start()
    }

    /**
     * A single reader thread feeding a queue. The naive version -- spawn a
     * thread per readLine with a join timeout -- leaves the previous thread
     * still blocked on the same BufferedReader, so two threads race on one
     * stream and lines get lost or doubled.
     */
    private class LinePump(input: InputStream) {
        private val queue = java.util.concurrent.LinkedBlockingQueue<String>()
        private val eof = java.util.concurrent.atomic.AtomicBoolean(false)

        init {
            Thread {
                try {
                    BufferedReader(InputStreamReader(input)).use { reader ->
                        while (true) {
                            val line = reader.readLine()
                            if (line == null) break
                            queue.put(line)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    eof.set(true)
                }
            }.apply { isDaemon = true; name = "agy-linepump" }.start()
        }

        /** Returns "" on timeout, null on EOF, otherwise the line. */
        fun next(timeoutMs: Long): String? {
            val v = queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
            if (v != null) return v
            return if (eof.get() && queue.isEmpty()) null else ""
        }
    }

    /** agy prints: "Open this link in a browser..." then a blank line then the URL. */
    private fun readUntilUrl(pump: LinePump): String? {
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            val line = pump.next(2_000) ?: return null
            if (line.isEmpty()) continue
            val trimmed = line.trim()
            runtime.logs.add("agy", trimmed)
            if (trimmed.startsWith("https://accounts.google.com")) return trimmed
        }
        return null
    }

    private class Outcome(val ok: Boolean, val detail: String?)

    private fun readLoginOutcome(input: LinePump): Outcome {
        val deadline = System.currentTimeMillis() + 120_000
        var last = ""
        while (System.currentTimeMillis() < deadline) {
            val line = input.next(3_000) ?: return Outcome(false, "agy exited before login completed")
            if (line.isEmpty()) continue
            last = line.trim()
            runtime.logs.add("agy", last)
            if (last.startsWith("Logged in as")) {
                return Outcome(true, last.removePrefix("Logged in as").trim().trimEnd('.'))
            }
            if (last.contains("couldn't log in", true)) {
                return Outcome(false, last)
            }
        }
        return Outcome(false, if (last.isBlank()) "timed out waiting for login" else last)
    }

    private fun awaitUserCode(url: String): String? {
        val latch = CountDownLatch(1)
        val holder = AtomicReference<String?>(null)
        OAuthBridge.expect { code, _ ->
            holder.set(code)
            latch.countDown()
        }
        main.post {
            val intent = Intent(activity, OAuthLoginActivity::class.java)
                .putExtra(OAuthLoginActivity.EXTRA_URL, url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
        }
        val done = latch.await(10, TimeUnit.MINUTES)
        OAuthBridge.cancelPending()
        return if (done) holder.get() else null
    }

    private fun startService() {
        try {
            val intent = Intent(activity, io.github.agy.app.runtime.AgyRuntimeService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                activity.startForegroundService(intent)
            } else {
                activity.startService(intent)
            }
        } catch (e: Exception) {
            runtime.events.log("system", "startForeground failed (continuing without FGS): " + e.message)
        }
    }

    companion object {
        const val METHOD_CHANNEL = "io.github.agy.app/runtime"
        const val EVENT_CHANNEL = "io.github.agy.app/runtime/events"
        private const val PREFS = "agy_runtime"
        private const val KEY_API_KEY = "GEMINI_API_KEY"
        private const val KEY_PROXY = "proxy_url"
        private const val KEY_BLOCK_SENSITIVE = "block_sensitive"
        private const val KEY_WRITABLE = "writable"
    }
}
