package io.github.agy.app.runtime

import android.content.Context
import java.io.File

/**
 * Single source of truth for the guest runtime.
 *
 * Held by AgyApplication so that a Flutter engine teardown does not kill the
 * agent, and so `start` stays idempotent: two proot instances would fight over
 * the same rootfs.
 */
class AgyRuntime(private val context: Context) {

    val events = RuntimeEvents()
    val logs = LogRingBuffer()

    private val installer = RootfsInstaller(context, events)
    private val proot = ProotProcess(context, events, logs)
    private val lock = Any()

    @Volatile
    var guestCwd: String = "/root/workspace"

    @Volatile
    var apiKey: String? = null
        set(value) {
            field = value
            proot.apiKey = value
        }

    @Volatile
    var proxyUrl: String? = null
        set(value) {
            field = value
            proot.proxyUrl = value
        }

    @Volatile
    private var agentRunning: Boolean = false

    @Volatile
    private var cachedRootfsSize: Long = -1L

    fun status(): RuntimeStatus {
        val installed = installer.isInstalled()
        if (cachedRootfsSize < 0 && installed) cachedRootfsSize = installer.rootfsSizeBytes()
        return RuntimeStatus(
            installed = installed,
            runtimeVersion = installer.installedVersion(),
            abi = currentAbi(),
            rootfsSize = if (cachedRootfsSize < 0) 0L else cachedRootfsSize,
            running = proot.isRunning(),
            agentRunning = agentRunning && proot.isRunning(),
            guestHome = "/root",
            guestCwd = guestCwd
        )
    }

    fun install(): RuntimeStatus {
        installer.ensureInstalled(force = false)
        cachedRootfsSize = -1L
        return status()
    }

    /** Idempotent: returns the live state instead of spawning a second proot. */
    fun start(cwd: String?): Pair<Boolean, String?> = synchronized(lock) {
        if (proot.isRunning()) {
            if (cwd != null) guestCwd = cwd
            true to null
        } else {
            try {
                installer.ensureInstalled(force = false)
                if (cachedRootfsSize < 0) cachedRootfsSize = installer.rootfsSizeBytes()
                val cwdSafe = (cwd ?: guestCwd).ifBlank { "/root/workspace" }
                File(installer.rootfsDir(), cwdSafe.removePrefix("/")).mkdirs()

                events.runtime("starting", "Starting Ubuntu + agy acp")
                events.agent("starting")
                proot.start(
                    installer.rootfsDir(),
                    listOf("/usr/local/bin/agy", "acp")
                )
                guestCwd = cwdSafe
                agentRunning = true
                events.runtime("ready", "proot ready")
                true to null
            } catch (e: Exception) {
                events.runtime("exited", e.message ?: "start failed", -1)
                agentRunning = false
                false to (e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun stop(): Boolean {
        events.agent("exited", 0)
        proot.stop()
        agentRunning = false
        events.runtime("exited", "stopped", 0)
        return true
    }

    fun agentRestart(): Pair<Boolean, String?> {
        proot.stop()
        agentRunning = false
        synchronized(lock) {
            return start(guestCwd)
        }
    }

    fun send(line: String): Boolean {
        val ok = proot.writeLine(line)
        if (!ok) events.log("system", "acpSend failed: process not running")
        return ok
    }

    fun markAgentReady() {
        agentRunning = true
        events.agent("ready")
    }

    fun currentAbi(): String {
        val abis = android.os.Build.SUPPORTED_ABIS
        return abis.firstOrNull() ?: "arm64-v8a"
    }

    fun rootfsDir(): File = installer.rootfsDir()

    fun runCatchingOpen(guestPath: String): Boolean =
        io.github.agy.app.dataexport.DataExportProvider.openInFilesApp(installer.rootfsDir(), context)
}
