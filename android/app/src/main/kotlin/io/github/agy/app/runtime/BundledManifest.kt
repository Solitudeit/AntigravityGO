package io.github.agy.app.runtime

import org.json.JSONObject

data class BundledManifest(
    val runtimeVersion: String,
    val abi: String,
    val agyVersion: String?,
    val rootfsFile: String,
    val rootfsSize: Long,
    val rootfsSha256: String?
) {
    companion object {
        fun parse(raw: String): BundledManifest {
            val o = JSONObject(raw)
            val rootfs = o.optJSONObject("rootfs")
            return BundledManifest(
                runtimeVersion = o.optString("runtimeVersion", "unknown"),
                abi = o.optString("abi", ""),
                agyVersion = o.optString("agyVersion", null),
                rootfsFile = rootfs?.optString("filename") ?: "rootfs.tar.xz",
                rootfsSize = rootfs?.optLong("size", 0L) ?: 0L,
                rootfsSha256 = rootfs?.optString("sha256", null)
            )
        }
    }
}
