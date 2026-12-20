package com.niki914.zafiro.app.trigger

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal class VoiceModels(context: Context) {
    private val root = context.noBackupFilesDir
    private val assets = context.assets

    enum class Pack(val tag: String, val folder: String, val size: Int, val sha256: String) {
        Speech("asr-models", "sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16", 24110855,
            "6ba68a01ff3c5445aaf2d61e9b97b026f1149dcc9049d11af3f44f55176341d8"),
        // Kroko ASR (Banafo), downloaded on demand. https://huggingface.co/Banafo/Kroko-ASR
        English("asr-models", "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06", 57267600,
            "c8676e5ff9ac2a85296e53ee0fd4d5fb1db6770e7a7647166eeafe349ade6834"),
        // Optional second pass. MIT, https://github.com/salute-developers/GigaAM
        Accurate("asr-models", "sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28", 166999918,
            "e4221f872c942dd8b552df3c855eb7a7a01ab11893a0aceae7578bef2b5b2b23"),
        Voice("tts-models", "vits-piper-ru_RU-denis-medium-int8", 21058905,
            "d710e29eb7854c42461d16d65d3cef753cc559639ca75806edc75ba71f23af66"),
    }

    private fun directory(pack: Pack) = File(root, pack.folder + "-" + pack.sha256.take(10) + "-v1")

    suspend fun cached(pack: Pack): File? = withContext(Dispatchers.IO) {
        directory(pack).takeIf { it.isDirectory }
    }

    suspend fun prepare(pack: Pack, progress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val target = directory(pack)
        if (target.isDirectory) return@withContext target
        progress(0)
        val staging = Files.createTempDirectory(root.toPath(), "voice-").toFile()
        try {
            val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/${pack.tag}/${pack.folder}.tar.bz2"
            val connection = URL(url).openConnection() as HttpsURLConnection
            val archive = File(staging, "pack.tar.bz2")
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                if (connection.responseCode != 200) throw IOException()
                connection.inputStream.use { input ->
                    archive.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        var count = 0
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            count += read
                            if (count > pack.size) throw IOException()
                            digest.update(buffer, 0, read)
                            out.write(buffer, 0, read)
                            progress((count * 100L / pack.size).toInt())
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != pack.sha256) throw IOException()
            val dir = File(staging, "model").apply { mkdir() }
            archive.inputStream().buffered().use { raw ->
                TarArchiveInputStream(BZip2CompressorInputStream(raw)).use { tar ->
                    while (true) {
                        ensureActive()
                        val entry = tar.nextEntry ?: break
                        val name = entry.name.removePrefix(pack.folder + "/")
                        if (!entry.isFile || name.isEmpty() || name.startsWith("test_wavs/")) continue
                        if (pack == Pack.Accurate && name !in setOf(
                            "tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.onnx", "LICENSE",
                        )) continue
                        val file = File(dir, name)
                        if (!file.canonicalPath.startsWith(dir.canonicalPath + "/")) throw IOException()
                        file.parentFile?.mkdirs()
                        file.outputStream().use { tar.copyTo(it) }
                    }
                }
            }
            ensureActive()
            if (pack == Pack.Speech) {
                // SentencePiece scores exported from the pinned archive's bpe.model for sherpa contextual bias.
                assets.open("zipformer-ru.vocab").use { input ->
                    File(dir, "bpe.vocab").outputStream().use { input.copyTo(it) }
                }
            }
            if (!dir.renameTo(target) && !target.isDirectory) throw IOException()
            target
        } finally {
            staging.deleteRecursively()
        }
    }
}
