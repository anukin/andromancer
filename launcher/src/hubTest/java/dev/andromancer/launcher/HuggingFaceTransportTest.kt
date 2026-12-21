package dev.andromancer.launcher

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class HuggingFaceTransportTest {
    private val url = "https://huggingface.co/Example/Model-1.7B/resolve/" + "a".repeat(40) + "/Model-Q4_K_M.gguf"
    private val location = "https://us.aws.cdn.hf.co/file?part=fixture"

    // Application interceptors return synthetic responses without proceeding to DNS or the network.
    private fun client(reply: (Request) -> Response) = OkHttpClient.Builder()
        .addInterceptor { reply(it.request()) }
        .build()

    private fun Request.reply(code: Int, vararg headers: Pair<String, String>,
                              body: ResponseBody = "data".toResponseBody()): Response {
        val result = Response.Builder().request(this).protocol(Protocol.HTTP_1_1)
            .code(code).message("Fixture").body(body)
        for ((key, value) in headers) result.addHeader(key, value)
        return result.build()
    }

    private fun refused(client: OkHttpClient, address: String = url, offset: Long = 0): IOException =
        assertThrows(IOException::class.java) {
            runBlocking {
                HuggingFaceTransport.read(client, address, offset, 4) { fail("Unexpected download") }
            }
        }

    @Test fun completeDownloadAcceptsOnlyPinnedPublicPaths() {
        var requests = 0
        val client = client { request ->
            requests++
            assertNull(request.header("Range"))
            assertEquals("identity", request.header("Accept-Encoding"))
            request.reply(200, "Content-Length" to "4")
        }
        runBlocking {
            HuggingFaceTransport.read(client, "$url?download=true", 0, 4) {
                assertEquals("data", it.readBytes().decodeToString())
            }
        }
        for (bad in listOf(
            url.replace("https:", "http:"), url.replace("huggingface.co", "huggingface.co.example.org"),
            url.replace("https://", "https://name@"), url.replace("a".repeat(40), "main"),
            url.replace(".gguf", ".zip"), "$url?access=fixture", location,
        )) refused(client, bad)
        for (bad in listOf(-1L, 4L, 5L)) refused(client, offset = bad)
        assertEquals(1, requests)
    }

    @Test fun boundsLargeRequestsAcrossRedirectsEvenAboveFourGiB() = runBlocking {
        val total = 5_027_783_488L
        val window = 128L * 1024 * 1024
        for (start in listOf(0L, (1L shl 32) + 4096)) {
            val end = start + window - 1
            val headers = mutableListOf<String?>()
            val client = client { request ->
                headers += request.header("Range")
                if (headers.size == 1) request.reply(302, "Location" to location)
                else request.reply(206, "Content-Range" to "bytes $start-$end/$total",
                    "Content-Length" to window.toString(),
                    body = Buffer().writeUtf8("GGUF").asResponseBody(contentLength = window))
            }
            // Only inspect the request and response prefix here. StagedModelTest checks the entire stream.
            var prefix = ""
            try {
                HuggingFaceTransport.read(client, url, start, total) { prefix = it.readNBytes(4).decodeToString() }
            } finally {
                assertEquals(listOf("bytes=$start-$end", "bytes=$start-$end"), headers)
            }
            assertEquals("GGUF", prefix)
        }
    }

    @Test fun rejectsIgnoredOrExtendedSegmentsWithoutHandingOverAStream() {
        val total = 5_027_783_488L
        for (code in listOf(200, 206)) {
            val client = client { request ->
                val body = Buffer().asResponseBody(contentLength = total)
                if (code == 200) request.reply(200, body = body)
                else request.reply(206, "Content-Range" to "bytes 0-${total - 1}/$total", body = body)
            }
            assertThrows(IOException::class.java) {
                runBlocking {
                    HuggingFaceTransport.read(client, url, 0, total) { fail("Ignored the requested end offset") }
                }
            }
        }
    }

    @Test fun resumeKeepsRangeAndIdentityAcrossPermittedRedirects() {
        val hosts = listOf("huggingface.co", "cdn-lfs.huggingface.co", "cdn-lfs-us-1.hf.co",
            "cas-bridge.xethub.hf.co", "us.aws.cdn.hf.co")
        val seen = mutableListOf<String>()
        val client = client { request ->
            seen += request.url.host
            assertEquals("bytes=2-", request.header("Range"))
            assertEquals("identity", request.header("Accept-Encoding"))
            for (name in listOf("Authorization", "Proxy-Authorization", "Cookie", "Referer")) {
                assertNull(request.header(name))
            }
            val next = hosts.getOrNull(seen.size)
            if (next == null) request.reply(206, "Content-Range" to "bytes 2-3/4",
                "Content-Length" to "2", body = "ta".toResponseBody())
            else request.reply(302, "Location" to "https://$next/file?part=fixture", "Set-Cookie" to "test=fixture")
        }
        var received = ""
        runBlocking {
            HuggingFaceTransport.read(client, url, 2, 4) { received = it.readBytes().decodeToString() }
        }
        assertEquals(hosts, seen)
        assertEquals("ta", received)
    }

    @Test fun validatesEveryHopBeforeFollowingAndLimitsLoops() {
        for (bad in listOf(
            "http://us.aws.cdn.hf.co/f", "https://us.aws.cdn.hf.co.evil.invalid/f",
            "https://evilcdn.hf.co/f", "https://cdn-lfs.hf.co:444/f", "https://name@cdn-lfs.hf.co/f",
            "https://random.hf.co/f", "https://127.0.0.1/f", "//cdn-lfs.hf.co/f",
        )) {
            var calls = 0
            refused(client { request ->
                calls++
                request.reply(307, "Location" to if (calls == 1) location else bad)
            })
            assertEquals(bad, 2, calls)
        }
        var count = 0
        refused(client { request ->
            count++
            request.reply(308, "Location" to location)
        })
        assertEquals(5, count)
    }

    @Test fun ignoredOrMismatchedRangesRequireExplicitRestartBeforeAnyAppend() {
        val valid = "Content-Range" to "bytes 2-3/4"
        val responses = listOf<(Request) -> Response>(
            { it.reply(200) }, { it.reply(416) }, { it.reply(206, body = "ta".toResponseBody()) },
            { it.reply(206, valid, valid, body = "ta".toResponseBody()) },
            { it.reply(206, valid, "Content-Length" to "1", body = "ta".toResponseBody()) },
            { it.reply(206, valid) },
        ) + listOf("bytes 1-3/4", "bytes 2-2/4", "bytes 2-3/5", "bytes 2-3/*").map { bad ->
            { request: Request -> request.reply(206, "Content-Range" to bad, body = "ta".toResponseBody()) }
        }
        for (response in responses) assertTrue(refused(client(response), offset = 2) is RestartDownload)
        assertFalse(refused(client { it.reply(403) }, offset = 2) is RestartDownload)
        refused(client { it.reply(200, "Content-Encoding" to "gzip") })
        refused(client { it.reply(200, "Content-Length" to "4", "Content-Length" to "4") })
        refused(client { it.reply(206, "Content-Range" to "bytes 1-3/4") })
    }

    @Test fun hidesNetworkDiagnosticsWithoutSwallowingStorageOrValidationErrors() {
        var attempts = 0
        val failure = refused(client { request ->
            attempts++
            if (attempts == 1) request.reply(302, "Location" to location)
            else throw IOException(request.url.toString())
        })
        assertEquals(2, attempts)
        assertFalse(failure.stackTraceToString().contains("part=fixture"))
        assertTrue(failure.message.orEmpty().contains("download"))
        val broken = object : ForwardingSource(Buffer()) {
            override fun read(sink: Buffer, byteCount: Long): Long = throw IOException(location)
        }
        val stream = client { it.reply(200, body = broken.buffer().asResponseBody(contentLength = 4)) }
        val interrupted = assertThrows(IOException::class.java) {
            runBlocking { HuggingFaceTransport.read(stream, url, 0, 4) { it.readBytes() } }
        }
        assertFalse(interrupted.stackTraceToString().contains("part=fixture"))
        assertTrue(interrupted.message.orEmpty().contains("download"))
        val client = client { it.reply(200) }
        for (error in listOf(IOException("Storage full"), IllegalArgumentException("Wrong file"))) {
            val caught = assertThrows(error.javaClass) {
                runBlocking { HuggingFaceTransport.read(client, url, 0, 4) { throw error } }
            }
            assertEquals(error.message, caught.message)
        }
    }

    @Test fun cancellationAbortsAStalledRead() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val cancelled = CountDownLatch(1)
        val blocked = object : ForwardingSource(Buffer()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                reading.complete(Unit)
                assertTrue("The call remained open", cancelled.await(5, TimeUnit.SECONDS))
                throw IOException("Closed")
            }
        }
        val client = client { it.reply(200, body = blocked.buffer().asResponseBody(contentLength = 4)) }
            .newBuilder().eventListener(object : EventListener() {
                override fun canceled(call: Call) { cancelled.countDown() }
            }).build()
        val download = launch { HuggingFaceTransport.read(client, url, 0, 4) { it.read() } }
        withTimeout(10_000) {
            reading.await()
            download.cancelAndJoin()
        }
        assertTrue(download.isCancelled)
        assertEquals(0L, cancelled.count)
    }
}
