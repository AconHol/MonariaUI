package ink.music.data.lx

import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val random = SecureRandom()
private fun hex(bytes: ByteArray) = buildString {
    for (b in bytes) {
        append(((b.toInt() and 255) shr 4).toString(16))
        append((b.toInt() and 15).toString(16))
    }
}

/** The parts of an address as the browsers' URL names them, or nothing if it is not one. */
private fun address(value: String, base: String): String {
    val url = (if (base.isEmpty()) value.trim().toHttpUrlOrNull() else base.toHttpUrlOrNull()?.resolve(value.trim())) ?: return ""
    return buildJsonObject {
        put("protocol", url.scheme + ":")
        put("username", url.encodedUsername)
        put("password", url.encodedPassword)
        put("hostname", if (':' in url.host) "[${url.host}]" else url.host)
        put("port", if (url.port == HttpUrl.defaultPort(url.scheme)) "" else url.port.toString())
        put("pathname", url.encodedPath)
        put("search", url.encodedQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty())
        put("hash", url.encodedFragment?.takeIf { it.isNotEmpty() }?.let { "#$it" }.orEmpty())
    }.toString()
}

private fun charset(label: String): Charset = when (label.lowercase()) {
    "", "utf8", "utf-8", "unicode-1-1-utf-8" -> Charsets.UTF_8
    "binary", "latin1", "ascii" -> Charsets.ISO_8859_1
    "ucs2", "ucs-2", "utf16le", "utf-16" -> Charsets.UTF_16LE
    else -> Charset.forName(label)
}

internal fun utility(args: Array<out Any?>): Any {
    val format = (args.getOrNull(2) as? String).orEmpty()
    fun bytes(i: Int = 1) = (args[i] as ByteArray).also { require(it.size <= MAX_BYTES) }
    return when (args[0]) {
        "from" -> {
            val text = args[1] as String
            require(text.length <= MAX_BYTES)
            when (format.lowercase()) {
                "hex" -> ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                "base64" -> Base64.getMimeDecoder().decode(text.replace('-', '+').replace('_', '/').trimEnd('=', ' ', '\n', '\r'))
                else -> text.toByteArray(charset(format))
            }
        }
        "text" -> when (format.lowercase()) {
            "hex" -> hex(bytes())
            "base64" -> Base64.getEncoder().encodeToString(bytes())
            else -> bytes().toString(charset(format))
        }
        "url" -> address(args[1] as String, format)
        "random" -> ByteArray((args[1] as Number).toInt().also { require(it in 0..65536) }).also(random::nextBytes)
        "md5" -> hex(MessageDigest.getInstance("MD5").digest(bytes()))
        "aes" -> {
            val mode = format.substringAfterLast('-').uppercase()
            require(mode in setOf("CBC", "ECB", "CTR"))
            val cipher = Cipher.getInstance("AES/$mode/" + if (mode == "CTR") "NoPadding" else "PKCS5Padding")
            val key = SecretKeySpec(bytes(3), "AES")
            if (mode == "ECB") cipher.init(Cipher.ENCRYPT_MODE, key)
            else cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(bytes(4)))
            cipher.doFinal(bytes())
        }
        "rsa" -> {
            require(format.length <= 4096)
            val der = Base64.getDecoder().decode(format.lineSequence().filterNot { it.startsWith("---") }.joinToString("").trim())
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der)) as RSAPublicKey
            val size = (key.modulus.bitLength() + 7) / 8
            require(size in 128..512 && bytes().size <= size)
            val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.doFinal(ByteArray(size - bytes().size) + bytes())
        }
        "inflate" -> InflaterInputStream(bytes().inputStream()).use { it.readLimited() }
        "deflate" -> ByteArrayOutputStream().apply { DeflaterOutputStream(this).use { it.write(bytes()) } }.toByteArray()
        else -> error("Unsupported utility")
    }
}
