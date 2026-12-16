package com.niki914.zafiro.repo

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

internal const val RELEASE_FEED = "https://api.github.com/repos/terminaldetector/zafiro/releases?per_page=30"
private const val RELEASE_DOWNLOAD = "https://github.com/terminaldetector/zafiro/releases/download/"
private val tagPattern = Regex("""zephyr-((?:0|[1-9]\d{0,8})\.(?:0|[1-9]\d{0,8})\.(?:0|[1-9]\d{0,8}))""")
private val digestPattern = Regex("""sha256:([0-9a-f]{64})""")

internal data class ZephyrRelease(
    val version: String,
    val preview: Boolean,
    val size: Long,
    val sha256: String,
    val notes: String,
) {
    val url get() = apkUrl(version)
}

private fun apkName(version: String) = "Zephyr-$version-arm64-v8a.apk"
private fun apkUrl(version: String) = "${RELEASE_DOWNLOAD}zephyr-$version/${apkName(version)}"
private fun JsonObject.field(name: String) = this[name] as? JsonPrimitive

// GitHub can put the designated latest stable release before newer previews.
internal fun newestRelease(body: String, currentVersion: String): ZephyrRelease? {
    val rows = Json.parseToJsonElement(body) as? JsonArray ?: throw IOException("Invalid release feed")
    val versions = compareBy<String>({ it.substringBefore('.').toInt() },
        { it.substringAfter('.').substringBefore('.').toInt() }, { it.substringAfterLast('.').toInt() })
    var newest: ZephyrRelease? = null
    var newerTag = false
    for (row in rows) {
        val release = row as? JsonObject ?: continue
        if (release.field("draft")?.booleanOrNull != false) continue
        val tag = release.field("tag_name")?.contentOrNull ?: continue
        val version = tagPattern.matchEntire(tag)?.groupValues?.get(1) ?: continue
        if (versions.compare(version, currentVersion) <= 0) continue
        newerTag = true
        val assets = release["assets"] as? JsonArray ?: continue
        val asset = assets.filterIsInstance<JsonObject>().singleOrNull {
            it.field("name")?.contentOrNull == apkName(version)
        } ?: continue
        if (asset.field("state")?.contentOrNull != "uploaded" ||
            asset.field("browser_download_url")?.contentOrNull != apkUrl(version)) continue
        val size = asset.field("size")?.longOrNull?.takeIf { it in 1..536870912L } ?: continue
        val digest = digestPattern.matchEntire(asset.field("digest")?.contentOrNull.orEmpty()) ?: continue
        if (newest == null || versions.compare(version, newest.version) > 0) {
            newest = ZephyrRelease(version, release.field("prerelease")?.booleanOrNull ?: true, size,
                digest.groupValues[1], release.field("body")?.contentOrNull.orEmpty().trim().take(4000))
        }
    }
    if (newest == null && newerTag) throw IOException("No verifiable ARM64 asset")
    return newest
}

internal class InvalidUpdate : IOException("APK verification failed")

internal fun verifyTransfer(
    source: InputStream,
    target: OutputStream?,
    release: ZephyrRelease,
    progress: (Int) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(128 * 1024)
    var total = 0L
    var percent = -1
    while (true) {
        val n = source.read(buffer)
        if (n < 0) break
        total += n
        if (total > release.size) throw InvalidUpdate()
        digest.update(buffer, 0, n)
        target?.write(buffer, 0, n)
        val next = (total * 100 / release.size).toInt()
        if (next != percent) {
            percent = next
            progress(next)
        }
    }
    if (total != release.size || digest.digest().joinToString("") { "%02x".format(it) } != release.sha256) {
        throw InvalidUpdate()
    }
}

internal data class ApkIdentity(val name: String, val version: String?, val code: Long, val certificate: String?)

internal fun isUpgrade(current: ApkIdentity, apk: ApkIdentity, expected: String): Boolean =
    current.name == "com.terminaldetector.zephyr" && apk.name == current.name &&
        apk.version == expected && apk.code > current.code &&
        !current.certificate.isNullOrBlank() && apk.certificate == current.certificate
