package com.slawa99.pockettv

import android.graphics.BitmapFactory
import android.net.Network
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** A score for the root of ytimg.com does not mean that thumbnail bytes load.
 * These are independent, uncached requests from the disposable player process.
 * No cookies, custom trust managers or redirects to arbitrary destinations. */
internal object CoverProbe {
    private const val MAX_BYTES = 512 * 1024
    const val LIMIT_MS = 16_000L
    val ids = listOf("aqz-KE-bpKQ", "M7lc1UVf-VE")

    fun check(network: Network, clip: Int): String? = checkPair(clip) { path ->
        val c = network.openConnection(URL("https://i.ytimg.com/vi/$path")) as HttpsURLConnection
        try {
            c.connectTimeout = 3200
            c.readTimeout = 3900
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("Cache-Control", "no-cache, no-store")
            c.setRequestProperty("Connection", "close")
            c.setRequestProperty("Accept", "image/jpeg")
            val status = c.responseCode
            if (status != 200) "HTTP $status"
            else if (c.contentLengthLong > MAX_BYTES) "слишком большой ответ"
            else c.inputStream.use { decode(c.contentType, it, c.contentLengthLong) }
        } finally { c.disconnect() }
    }

    // A thumbnail rendition can disappear while the clip is still playable.
    // Retry only an explicit 404/410 and never count the same image twice.
    internal fun checkPair(clip: Int, get: (String) -> String?): String? {
        val primary = ids[clip]
        var usedPrimaryHq = false
        for (i in 0..1) {
            val error = try {
                val id = ids[clip xor i]
                val failure = get("$id/mqdefault.jpg")
                if (failure == "HTTP 404" || failure == "HTTP 410") {
                    val alternate = if (usedPrimaryHq) id else primary
                    usedPrimaryHq = true
                    get("$alternate/hqdefault.jpg")
                } else failure
            } catch (_: SocketTimeoutException) { "тайм-аут" }
            catch (e: Exception) { e.javaClass.simpleName }
            if (error != null) return "Обложка ${i+1}/2 · $error"
        }
        return null
    }

    internal fun decode(type: String?, input: InputStream, expected: Long): String? {
        if (type?.substringBefore(';')?.trim()?.lowercase() !in setOf("image/jpeg", "image/jpg"))
            return "вместо изображения получен другой ответ"
        val bytes = ByteArrayOutputStream()
        val block = ByteArray(8192)
        while (true) {
            val n = input.read(block)
            if (n < 0) break
            if (n == 0 || bytes.size() + n > MAX_BYTES) return "неверный размер"
            bytes.write(block,0,n)
        }
        val data = bytes.toByteArray()
        if (data.size < 4 || (expected >= 0 && data.size.toLong() != expected) ||
            data[0] != 0xff.toByte() || data[1] != 0xd8.toByte() ||
            data[data.size-2] != 0xff.toByte() || data.last() != 0xd9.toByte())
            return "неполный JPEG"
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data,0,data.size,info)
        if (info.outWidth !in 240..1280 || info.outHeight !in 135..960) return "неверное разрешение"
        val bitmap = BitmapFactory.decodeByteArray(data,0,data.size) ?: return "ошибка декодирования"
        bitmap.recycle()
        return null
    }
}
