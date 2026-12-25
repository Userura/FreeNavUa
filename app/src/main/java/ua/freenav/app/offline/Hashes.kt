package ua.freenav.app.offline

import java.io.File
import java.security.MessageDigest

/** SHA-256 helpers for file verification. */
object Hashes {
    fun sha256(file: File): String = sha256 { digest ->
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
    }

    fun sha256(text: String): String = sha256 { it.update(text.toByteArray(Charsets.UTF_8)) }

    private inline fun sha256(block: (MessageDigest) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256")
        block(md)
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
