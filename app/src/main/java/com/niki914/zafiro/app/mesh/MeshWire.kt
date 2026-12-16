package com.niki914.zafiro.app.mesh

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.URI
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun validRelay(url: String) = runCatching {
    val uri = URI(url)
    uri.scheme.equals("wss", true) && !uri.host.isNullOrBlank() && uri.rawPath == "/mesh" &&
        uri.userInfo == null && uri.rawQuery == null && uri.fragment == null &&
        (uri.port == -1 || uri.port in 1..65535)
}.getOrDefault(false)

internal data class MeshPeer(val id: String, val name: String, val key: ECPublicKey)
internal class Packet(
    val id: String, val from: MeshPeer, val kind: String, val text: String, val reply: String, val sent: Long,
)
internal class Received(val packet: Packet?, val forward: String?, val routeId: String)

// Binary, length-bounded frames. A group envelope for discovery and hop limits,
// and a separate authenticated ECDH envelope for each recipient. Keys live for one session.
internal class MeshWire(secret: String, val name: String) {
    companion object {
        private val random = SecureRandom()
        private fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)
        private val code = Regex("[0-9a-f]{64}")
        private val identifier = Regex("[0-9a-f]{24}")
        private fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        private fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        fun newSecret() = bytes(32).hex()
        fun newId() = bytes(12).hex()
        fun roomId(secret: String) =
            if (code.matches(secret)) hash("zephyr-mesh-v1:$secret".toByteArray()).hex() else ""
        fun validName(value: String) = value.length in 1..32 && value.isNotBlank() &&
            value.none { it.isISOControl() || it.category == CharCategory.FORMAT }
        private fun pack(write: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().let {
            DataOutputStream(it).write()
            it.toByteArray()
        }
        private fun ByteArray.reader() = DataInputStream(ByteArrayInputStream(this))
        private fun crypt(encrypt: Boolean, key: SecretKeySpec, data: ByteArray, aad: ByteArray): ByteArray {
            val iv = if (encrypt) bytes(12) else data.copyOfRange(0, 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return if (encrypt) iv + cipher.doFinal(data) else cipher.doFinal(data, 12, data.size - 12)
        }
    }

    val room = roomId(secret).also { require(it.isNotEmpty() && validName(name)) }
    private val group = SecretKeySpec(secret.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), "AES")
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val publicBytes = pair.public.encoded
    val self = hash(publicBytes).hex().take(24)
    private val pairs = linkedMapOf<String, SecretKeySpec>()

    private fun key(peer: MeshPeer) = pairs.getOrPut(peer.id) {
        if (pairs.size >= 32) pairs.remove(pairs.keys.first())
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(pair.private)
        agreement.doPhase(peer.key, true)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(group.encoded, "HmacSHA256"))
        mac.update("zephyr-pair-v1".toByteArray())
        SecretKeySpec(mac.doFinal(agreement.generateSecret()), "AES")
    }

    private fun wrap(hops: Int, raw: ByteArray): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(crypt(true, group, byteArrayOf(hops.toByte()) + raw, byteArrayOf(1)))

    fun encode(to: MeshPeer?, id: String, kind: String, text: String, reply: String, now: Long): String {
        require(text.length <= 4000 && identifier.matches(id))
        val header = pack {
            writeLong(now)
            writeUTF(id)
            writeUTF(to?.id.orEmpty())
            writeByte(publicBytes.size)
            write(publicBytes)
            writeUTF(name)
            if (to == null) writeUTF(text)
        }
        val payload = if (to == null) {
            require(kind == "hello")
            Signature.getInstance("SHA256withECDSA").run {
                initSign(pair.private)
                update(header)
                sign()
            }
        } else crypt(true, key(to), pack { writeUTF(kind); writeUTF(text); writeUTF(reply) }, header)
        // At most one intermediate phone in a triangle.
        return wrap(1, header + payload)
    }

    fun decode(frame: String, now: Long): Received? = try {
        read(frame, now)
    } catch (_: Exception) {
        null
    }

    private fun read(frame: String, now: Long): Received? {
        require(frame.length in 1..49152)
        val clear = crypt(false, group, Base64.getUrlDecoder().decode(frame), byteArrayOf(1))
        val hops = clear[0].toInt()
        require(hops in 0..1)
        val raw = clear.copyOfRange(1, clear.size)
        val input = raw.reader()
        val sent = input.readLong()
        require(sent in (now - 150000)..(now + 30000))
        val id = input.readUTF()
        val target = input.readUTF()
        require(identifier.matches(id) && (target.isEmpty() || identifier.matches(target)))
        val pub = ByteArray(input.readUnsignedByte()).also(input::readFully)
        val source = hash(pub).hex().take(24)
        if (source == self) return null
        val name = input.readUTF()
        require(validName(name))
        val hello = if (target.isEmpty()) input.readUTF() else ""
        require(hello.length <= 200)
        val header = raw.copyOfRange(0, raw.size - input.available())
        val body = ByteArray(input.available()).also(input::readFully)
        val route = "$source:$id"
        if (target.isNotEmpty() && target != self) {
            return if (hops == 1) Received(null, wrap(0, raw), route) else null
        }
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pub)) as ECPublicKey
        require(publicKey.encoded.contentEquals(pub) && publicKey.params.order == (pair.public as ECPublicKey).params.order)
        val peer = MeshPeer(source, name, publicKey)
        if (target.isEmpty()) {
            require(sent >= now - 45000)
            val valid = Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey)
                update(header)
                verify(body)
            }
            require(valid)
            return Received(Packet(id, peer, "hello", hello, "", sent), if (hops == 1) wrap(0, raw) else null, route)
        }
        val data = crypt(false, key(peer), body, header).reader()
        val packet = Packet(id, peer, data.readUTF(), data.readUTF(), data.readUTF(), sent)
        require(data.available() == 0 && packet.text.length <= 4000 && packet.kind.length <= 10)
        require(packet.reply.isEmpty() || identifier.matches(packet.reply))
        return Received(packet, null, route)
    }
}
