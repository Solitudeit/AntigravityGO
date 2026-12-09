package io.github.agy.app.runtime

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Streams assets/runtime/rootfs.tar.xz into filesDir/rootfs.
 *
 * Symlinks are recreated literally: a relative link such as `lib -> usr/lib`
 * and an absolute link such as `/usr/bin/mawk` are both stored as-is.
 * Under proot, absolute guest paths are translated back into the guest root,
 * so keeping them literal is what makes the rootfs behave like a real Ubuntu.
 * Using canonical resolution here would instead follow HOST semantics and
 * either break the link or point outside the rootfs.
 */
class RootfsInstaller(
    private val context: Context,
    private val events: RuntimeEvents
) {

    fun rootfsDir(): File = File(context.filesDir, "rootfs")
    private fun stagingDir(): File = File(context.filesDir, "rootfs-staging")
    private fun versionStamp(): File = File(rootfsDir(), ".agy-runtime-version")

    fun isInstalled(): Boolean {
        val agy = File(rootfsDir(), "usr/local/bin/agy")
        return agy.isFile && agy.length() > 0
    }

    fun installedVersion(): String? {
        val f = versionStamp()
        return if (f.isFile) f.readText().trim().ifBlank { null } else null
    }

    @Synchronized
    fun ensureInstalled(force: Boolean = false): BundledManifest {
        val manifest = readManifest()
        if (!force && isInstalled() && installedVersion() == manifest.runtimeVersion) {
            events.log("system", "Rootfs already installed (${manifest.runtimeVersion})")
            return manifest
        }

        val staging = stagingDir()
        if (staging.exists()) staging.deleteRecursively()
        if (!staging.mkdirs()) error("cannot create staging dir")

        events.runtime("starting", "Installing bundled rootfs...")
        events.install("extract", 0.0, "Extracting rootfs (${manifest.rootfsSize} bytes)")

        val total = manifest.rootfsSize.coerceAtLeast(1L)
        var lastPct = -1

        context.assets.open("flutter_assets/runtime/${manifest.rootfsFile}").use { raw ->
            CountingInputStream(raw).use { counted ->
                XZCompressorInputStream(counted, true).use { xz ->
                    TarArchiveInputStream(xz).use { tar ->
                        val root: Path = staging.toPath().toAbsolutePath().normalize()
                        var entry = tar.nextEntry
                        while (entry != null) {
                            val name = entry.name.removePrefix("./")
                            if (name.isNotBlank() && name != ".") {
                                val target = root.resolve(name).normalize()
                                if (!target.startsWith(root)) {
                                    throw IllegalStateException("Tar entry escapes staging rootfs: $name")
                                }
                                when {
                                    entry.isDirectory -> Files.createDirectories(target)
                                    entry.isSymbolicLink -> {
                                        Files.createDirectories(target.parent)
                                        if (!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                                            try {
                                                Files.createSymbolicLink(target, Paths.get(entry.linkName))
                                            } catch (e: Exception) {
                                                events.log("system", "symlink failed $name -> ${entry.linkName}: ${e.message}")
                                            }
                                        }
                                    }
                                    entry.isLink -> {
                                        // hard link: resolve within staging
                                        val src = root.resolve(entry.linkName.removePrefix("./")).normalize()
                                        Files.createDirectories(target.parent)
                                        try {
                                            if (src.startsWith(root) && Files.exists(src)) {
                                                Files.createLink(target, src)
                                            }
                                        } catch (_: Exception) {
                                        }
                                    }
                                    else -> {
                                        Files.createDirectories(target.parent)
                                        Files.newOutputStream(target).use { out -> tar.copyTo(out) }
                                        if (entry.mode and 0b001_001_001 != 0) {
                                            target.toFile().setExecutable(true, false)
                                        }
                                    }
                                }
                            }
                            val pct = ((counted.count * 100) / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                events.install("extract", counted.count.toDouble() / total, null)
                            }
                            entry = tar.nextEntry
                        }
                    }
                }
            }
        }

        events.install("verify", 1.0, "Verifying rootfs & agy binary")
        val agy = File(staging, "usr/local/bin/agy")
        if (!agy.isFile || agy.length() == 0L) {
            staging.deleteRecursively()
            throw IllegalStateException("Extracted rootfs is missing /usr/local/bin/agy")
        }

        val finalDir = rootfsDir()
        val old = File(context.filesDir, "rootfs-old")
        if (old.exists()) old.deleteRecursively()
        if (finalDir.exists() && !finalDir.renameTo(old)) {
            throw IllegalStateException("Failed to swap staged rootfs into place")
        }
        if (!staging.renameTo(finalDir)) {
            throw IllegalStateException("Failed to swap staged rootfs into place")
        }
        old.deleteRecursively()

        versionStamp().writeText(manifest.runtimeVersion)
        events.install("done", 1.0, "Rootfs installation complete.")
        events.runtime("ready", "Rootfs installation complete.")
        events.log("system", "Rootfs installation complete.")
        return manifest
    }

    fun readManifest(): BundledManifest =
        context.assets.open("flutter_assets/runtime/manifest.json").use { input ->
            BundledManifest.parse(input.readBytes().decodeToString())
        }

    fun rootfsSizeBytes(): Long {
        val root = rootfsDir()
        if (!root.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            val children = f.listFiles() ?: continue
            for (c in children) {
                if (c.isDirectory) stack.add(c) else total += c.length()
            }
        }
        return total
    }

    private class CountingInputStream(inStream: InputStream) : FilterInputStream(inStream) {
        var count: Long = 0L
            private set
        private val buf = ByteArray(64 * 1024)

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) count++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) count += n
            return n
        }

        override fun skip(n: Long): Long {
            val s = super.skip(n)
            if (s > 0) count += s
            return s
        }
    }
}
