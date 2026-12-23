package com.niki914.zafiro.app.mesh

import java.util.Base64

internal enum class MeshRole { Group, Hub, Device }

// The invitation is a bearer secret for this room. Never save it to disk, log it or place it in a URL.
internal class MeshInvite(
    val secret: String, val relay: String, val local: Boolean, val bluetooth: Boolean,
    val hub: String, val expires: Long,
) {
    val role get() = if (hub.isEmpty()) MeshRole.Group else MeshRole.Device

    fun encode(): String {
        val flags = (if (local) 1 else 0) + (if (bluetooth) 2 else 0)
        val address = Base64.getUrlEncoder().withoutPadding().encodeToString(relay.toByteArray())
        return "ZEPHYR-MESH-1:$expires:$flags:$hub:$secret:$address"
    }

    override fun toString() = "MeshInvite(redacted)"

    companion object {
        const val LIFETIME = 300_000L
        private val hubId = Regex("[0-9a-f]{24}")
        fun parse(input: String, now: Long): MeshInvite? {
            if (input.length !in 1..900) return null
            val parts = input.split(':', limit = 6)
            if (parts.size != 6 || parts[0] != "ZEPHYR-MESH-1") return null
            val expires = parts[1].toLongOrNull() ?: return null
            if (expires <= now || expires > now + LIFETIME + 30_000) return null
            val flags = parts[2].toIntOrNull()?.takeIf { it in 0..3 } ?: return null
            if (parts[3].isNotEmpty() && !hubId.matches(parts[3])) return null
            if (MeshWire.roomId(parts[4]).isEmpty()) return null
            val url = runCatching { Base64.getUrlDecoder().decode(parts[5]).decodeToString() }.getOrNull() ?: return null
            if (url.length > 512 || (if (url.isEmpty()) flags == 0 else !validRelay(url))) return null
            return MeshInvite(parts[4], url, flags and 1 != 0, flags and 2 != 0, parts[3], expires)
                .takeIf { it.encode() == input }
        }
    }
}
