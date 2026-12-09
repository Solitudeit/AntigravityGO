package io.github.agy.app.dataexport

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Maps a guest path (what the agent sees inside proot) onto the host rootfs.
 *
 * Three rules, all load-bearing:
 *  1. Paths are only ever derived from the guest rootfs. No ad-hoc
 *     `File(filesDir, ...)` concatenation, or the whitelist and the symlink
 *     guard stop meaning anything.
 *  2. Symlinks are resolved with GUEST semantics. In the rootfs, `/usr/lib/x`
 *     means the guest's /usr/lib, not Android's. `canonicalFile` would resolve
 *     against the host and both break working links and slip past the boundary
 *     check, so links are expanded segment by segment with an absolute target
 *     restarting from the guest root (max 16 hops).
 *  3. Even after resolution the host path must still live under the rootfs.
 *     A guest can `ln -s` to somewhere under filesDir; this is what stops it.
 */
object DataRoot {

    data class Policy(val blockSensitive: Boolean = true, val writable: Boolean = true) {
        override fun toString(): String =
            "Policy(blockSensitive=" + blockSensitive + ", writable=" + writable + ")"
    }

    private val SENSITIVE_PREFIXES = listOf(
        "root/.gemini",
        "root/.ssh",
        "root/.git-credentials",
        "root/.config/gh",
        "root/.netrc",
        "root/.aws",
        "root/.docker/config.json",
        "root/.gnupg"
    )

    private val HIDDEN_DIRS = setOf("proc", "sys", "dev", "run")

    @Volatile
    private var policy = Policy()

    @Volatile
    private var rootfs: File? = null

    fun installPolicy(p: Policy) {
        policy = p
    }

    fun currentPolicy(): Policy = policy

    fun attachRootfs(dir: File) {
        rootfs = dir
    }

    fun rootfsDir(): File? {
        rootfs?.let { return it }
        val ctx = io.github.agy.app.AgyApplication.app()
        val f = File(ctx.filesDir, "rootfs")
        if (f.isDirectory) rootfs = f
        return rootfs
    }

    data class ResolvedEntry(val guestPath: String, val host: File, val isDirectory: Boolean)

    fun normalizeGuest(guestPath: String): String {
        val raw = guestPath.trim().trimStart('/')
        val parts = ArrayDeque<String>()
        for (seg in raw.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun isSensitive(guestPath: String): Boolean {
        val g = normalizeGuest(guestPath)
        return SENSITIVE_PREFIXES.any { g == it || g.startsWith(it + "/") }
    }

    private fun isHiddenTopLevel(guestPath: String): Boolean {
        val g = normalizeGuest(guestPath)
        val first = g.substringBefore('/')
        return first in HIDDEN_DIRS
    }

    /** Resolves to a host File, honouring guest symlink semantics. */
    fun resolve(guestPath: String, allowSensitive: Boolean = false): File? {
        val base = rootfsDir() ?: return null
        val basePath = base.canonicalFile.toPath()
        val guest = normalizeGuest(guestPath)

        if (!allowSensitive && policy.blockSensitive && isSensitive(guest)) return null
        if (isHiddenTopLevel(guest)) return null

        val pending = ArrayDeque<String>()
        if (guest.isNotEmpty()) guest.split('/').forEach { pending.addLast(it) }

        var current: Path = basePath
        var hops = 0

        while (pending.isNotEmpty()) {
            val seg = pending.removeFirst()
            when (seg) {
                "", "." -> {}
                ".." -> current = current.parent ?: basePath
                else -> {
                    val next = current.resolve(seg)
                    if (Files.isSymbolicLink(next)) {
                        if (++hops > 16) return null
                        val linkTarget = Files.readSymbolicLink(next).toString()
                        if (linkTarget.startsWith("/")) {
                            // absolute guest path: restart from the guest root
                            current = basePath.resolve(linkTarget.trimStart('/')).normalize()
                            if (!current.startsWith(basePath)) return null
                        } else {
                            val expanded = current.resolve(linkTarget).normalize()
                            if (!expanded.startsWith(basePath)) return null
                            current = expanded
                        }
                        // expand the target's own segments
                        val rel = basePath.relativize(current).toString()
                        if (rel.isNotEmpty()) {
                            rel.split('/').filter { it.isNotEmpty() }.forEach { pending.addLast(it) }
                            current = basePath
                        }
                    } else {
                        current = next
                    }
                }
            }
        }

        val host = current.normalize()
        if (!host.startsWith(basePath)) return null
        return host.toFile()
    }

    fun resolveChecked(guestPath: String): File? {
        val f = resolve(guestPath) ?: return null
        val base = rootfsDir()?.canonicalFile ?: return null
        // final backstop against host-semantics escapes
        val canonical = try {
            f.canonicalFile
        } catch (_: Exception) {
            return null
        }
        return if (canonical.path.startsWith(base.path)) f else null
    }

    fun children(guestPath: String): List<ResolvedEntry> {
        val dir = resolveChecked(guestPath) ?: return emptyList()
        val list = dir.listFiles() ?: return emptyList()
        val out = ArrayList<ResolvedEntry>(list.size)
        for (f in list) {
            val name = f.name
            val childGuest = if (guestPath.isBlank()) name else guestPath.trimEnd('/') + "/" + name
            if (policy.blockSensitive && isSensitive(childGuest)) continue
            if (isHiddenTopLevel(childGuest)) continue
            val isDir = try { Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS) } catch (_: Exception) { false }
            out.add(ResolvedEntry(childGuest, f, isDir || f.isDirectory))
        }
        out.sortBy { it.guestPath.lowercase() }
        return out
    }

    fun canWrite(): Boolean = policy.writable

    fun displayName(guestPath: String): String {
        val g = normalizeGuest(guestPath)
        if (g.isEmpty()) return "agy-data"
        return g.substringAfterLast('/')
    }
}
