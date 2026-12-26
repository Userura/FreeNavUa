package ua.freenav.app.alerts

import ua.freenav.app.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads the public alerts.in.ua situation report. This endpoint is
 * open (no token) and is made for automated readers:
 * https://alerts.in.ua/llms.txt
 */
object AlertApi {
    const val URL = "https://alerts.in.ua/llm"

    fun fetch(url: String = URL, timeoutMs: Int = 12_000): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "FreeNavUa/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "text/markdown, text/plain")
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("сервер відповів $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val b = StringBuilder()
                val buf = CharArray(8192)
                var total = 0
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_CHARS) throw IOException("звіт про тривоги завеликий")
                    b.append(buf, 0, n)
                }
                b.toString()
            }
        } finally {
            conn.disconnect()
        }
    }

    private const val MAX_CHARS = 2_000_000
}
