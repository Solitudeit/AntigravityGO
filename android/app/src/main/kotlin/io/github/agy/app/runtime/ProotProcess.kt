package io.github.agy.app.runtime

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the single proot + `agy acp` child process.
 *
 * Everything here is about getting an *executable* binary to run under
 * Android's SELinux policy:
 *  - proot itself lives in nativeLibraryDir (the only exec-permitted place)
 *  - PROOT_LOADER points at libproot-loader.so, also in nativeLibraryDir
 *  - the guest filesystem is reached through -r and needs no exec permission,
 *    because proot feeds it to the loader rather than exec'ing it directly
 */
class ProotProcess(
    private val context: Context,
    private val events: RuntimeEvents,
    private val logs: LogRingBuffer
) {

    @Volatile
    private var process: Process? = null
    private val running = AtomicBoolean(false)

    @Volatile
    var proxyUrl: String? = null

    @Volatile
    var apiKey: String? = null

    fun isRunning(): Boolean = running.get() && process?.isAlive == true

    private fun nativeLib(name: String): File =
        File(context.applicationInfo.nativeLibraryDir, name)

    fun start(rootfs: File, guestCommand: List<String>): Process {
        if (isRunning()) return process!!

        val proot = nativeLib("libproot.so")
        val loader = nativeLib("libproot-loader.so")
        if (!proot.isFile) throw IllegalStateException("Missing proot binary in nativeLibraryDir")
        if (!loader.isFile) throw IllegalStateException("Missing proot loader in nativeLibraryDir")

        val tmp = File(context.filesDir, "proot-tmp").apply { mkdirs() }

        val cmd = mutableListOf(
            proot.absolutePath,
            "-0",
            "--link2symlink",
            "-r", rootfs.absolutePath,
            "-b", "/proc",
            "-b", "/dev",
            "-b", "/sys",
            "-b", "/dev/pts",
            "-w", "/root"
        )
        cmd.addAll(guestCommand)

        val pb = ProcessBuilder(cmd)
        pb.directory(context.filesDir)
        pb.redirectErrorStream(false)
        pb.environment().apply {
            put("PROOT_LOADER", loader.absolutePath)
            put("PROOT_TMP_DIR", tmp.absolutePath)
            put("PROOT_NO_SECCOMP", "1")
            put("LD_LIBRARY_PATH", context.applicationInfo.nativeLibraryDir)
            put("HOME", "/root")
            put("PATH", "/usr/local/bin:/usr/bin:/bin")
            put("TERM", "xterm-256color")
            put("LANG", "C.UTF-8")
            put("TMPDIR", "/tmp")
            // agy talks to Google; without these the token exchange and every
            // model call time out on a device that reaches the internet only
            // through a local proxy (Clash / v2ray on 127.0.0.1:1280).
            proxyUrl?.takeIf { it.isNotBlank() }?.let {
                put("HTTPS_PROXY", it)
                put("HTTP_PROXY", it)
                put("ALL_PROXY", it)
                put("https_proxy", it)
                put("http_proxy", it)
                put("all_proxy", it)
            }
            // agy's gemini-api-key auth reads this env var; the apiKey field of
            // an ACP authenticate request is received but ignored upstream.
            apiKey?.takeIf { it.isNotBlank() }?.let { put("GEMINI_API_KEY", it) }
        }

        events.log("proot", "Launching proot + " + guestCommand.joinToString(" "))
        logs.add("proot", cmd.joinToString(" "))

        val p = pb.start()
        process = p
        running.set(true)

        Thread({ pump(p.inputStream, true) }, "agy-stdout").apply { isDaemon = true }.start()
        Thread({ pump(p.errorStream, false) }, "agy-stderr").apply { isDaemon = true }.start()
        Thread({
            val code = try { p.waitFor() } catch (_: InterruptedException) { -1 }
            running.set(false)
            events.agent("exited", code)
            events.log("agy", "agy acp exited with code " + code)
        }, "agy-waiter").apply { isDaemon = true }.start()

        return p
    }

    private fun pump(input: java.io.InputStream, stdout: Boolean) {
        try {
            BufferedReader(InputStreamReader(input)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) continue
                    logs.add(if (stdout) "agy" else "stderr", line)
                    if (stdout) events.stdout(line) else events.stderr(line)
                }
            }
        } catch (_: Exception) {
        }
    }

    /** One NDJSON frame, no trailing newline from the caller. */
    @Synchronized
    fun writeLine(line: String): Boolean {
        val p = process ?: return false
        if (!p.isAlive) return false
        return try {
            val out = p.outputStream
            out.write(line.toByteArray())
            out.write('\n'.code)
            out.flush()
            true
        } catch (e: Exception) {
            events.log("system", "acpSend failed: " + e.message)
            false
        }
    }

    @Synchronized
    fun stop() {
        val p = process ?: return
        try {
            p.outputStream.close()
        } catch (_: Exception) {
        }
        try {
            if (p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) return
        } catch (_: Exception) {
        }
        try {
            p.destroy()
            if (p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) return
        } catch (_: Exception) {
        }
        try {
            p.destroyForcibly()
        } catch (_: Exception) {
        }
        process = null
        running.set(false)
    }
}
