package dev.andromancer.launcher

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class RestartDownload : IOException()

internal const val MODEL_SEGMENT_BYTES = 128L * 1024 * 1024

/** One segment of a public, revision-pinned model. The caller checks lengths and the whole-file digest. */
internal object HuggingFaceTransport {
    private const val MAX_REDIRECTS = 4
    private const val NAME = "[A-Za-z0-9][A-Za-z0-9._-]*"
    private val source = Regex("""https://huggingface\.co/$NAME/$NAME/resolve/[0-9a-f]{40}/$NAME\.gguf(?:\?download=true)?""")
    private val cdn = Regex("""(?:[a-z0-9-]+\.)+cdn\.hf\.co|cas-bridge\.xethub\.hf\.co|cdn-lfs(?:-[a-z]{2}-[0-9]+)?\.(?:hf\.co|huggingface\.co)""")
    private val redirects = setOf(301, 302, 303, 307, 308)

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(2, TimeUnit.HOURS)
        // OkHttp can follow a 503 with Retry-After: 0 or a coalesced 421 even with retries disabled.
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code == 503 || response.code == 421) {
                response.close()
                failed()
            }
            response
        }
        .build()

    private fun failed(): Nothing = throw IOException("Could not download the model.")

    // Keep signed locations and server diagnostics out of exceptions, including chained causes.
    private inline fun <T> network(block: () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        failed()
    }

    private class ModelStream(input: InputStream) : FilterInputStream(input) {
        override fun read() = network { super.read() }
        override fun read(bytes: ByteArray, offset: Int, length: Int) = network { super.read(bytes, offset, length) }
        override fun skip(count: Long) = network { super.skip(count) }
        override fun available() = network { super.available() }
        override fun close() = network { super.close() }
    }

    private fun redirect(response: Response): HttpUrl {
        val value = response.headers("Location").singleOrNull() ?: failed()
        if (!value.startsWith("https://") || value.any { it <= ' ' || it == '\\' || it == '#' }) failed()
        val url = value.toHttpUrlOrNull() ?: failed()
        if (url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.host.length > 253 || !cdn.matches(url.host)) failed()
        return url
    }

    private fun checkResponse(response: Response, offset: Long, end: Long, size: Long) {
        fun mismatch(): Nothing = if (offset > 0) throw RestartDownload() else failed()
        val range = response.headers("Content-Range")
        val last = end - 1
        when (response.code) {
            200 -> if (offset > 0 || end != size || range.isNotEmpty()) mismatch()
            206 -> if (range.singleOrNull() != "bytes $offset-$last/$size") mismatch()
            416 -> mismatch()
            else -> failed()
        }
        val encoding = response.headers("Content-Encoding")
        if (encoding.isNotEmpty() && !encoding.singleOrNull().equals("identity", ignoreCase = true)) failed()
        val lengths = response.headers("Content-Length")
        if (lengths.isNotEmpty() && lengths.singleOrNull() != (end - offset).toString()) mismatch()
        val length = response.body?.contentLength() ?: failed()
        if (length != -1L && length != end - offset) mismatch()
    }

    suspend fun read(url: String, offset: Long, size: Long, consume: suspend (InputStream) -> Unit) =
        read(client, url, offset, size, consume)

    internal suspend fun read(calls: Call.Factory, url: String, offset: Long, size: Long,
                              consume: suspend (InputStream) -> Unit) = withContext(Dispatchers.IO) {
        if (offset < 0 || offset >= size || !source.matches(url)) failed()
        val end = offset + minOf(MODEL_SEGMENT_BYTES, size - offset)
        var target = url.toHttpUrlOrNull() ?: failed()
        for (hop in 0..MAX_REDIRECTS) {
            ensureActive()
            val request = Request.Builder().url(target).header("Accept-Encoding", "identity")
            if (end < size) request.header("Range", "bytes=$offset-${end - 1}")
            else if (offset > 0) request.header("Range", "bytes=$offset-")
            val call = calls.newCall(request.build())
            // A blocking execute/read cannot observe coroutine cancellation until the socket closes.
            val done = CompletableDeferred<Unit>()
            launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    done.await()
                } catch (cancelled: CancellationException) {
                    call.cancel()
                    throw cancelled
                }
            }
            try {
                network { call.execute() }.use { response ->
                    ensureActive()
                    if (response.code in redirects) {
                        if (hop == MAX_REDIRECTS) failed()
                        target = network { redirect(response) }
                    } else {
                        checkResponse(response, offset, end, size)
                        consume(ModelStream(requireNotNull(response.body).byteStream()))
                        return@withContext
                    }
                }
            } catch (failure: IOException) {
                ensureActive()
                throw failure
            } finally {
                done.complete(Unit)
            }
        }
    }
}
