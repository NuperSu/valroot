package io.valroot.ui.host

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceSyncWebDavTest {
    private val directory = Files.createTempDirectory("webdav-test")

    @AfterTest
    fun cleanup() {
        directory.toFile().deleteRecursively()
    }

    private class Reply(
        private val status: Int,
        private val payload: ByteArray = byteArrayOf(),
        private val etag: String? = null,
        private val dav: String? = null,
        private val lockToken: String? = null,
        private val interrupted: Boolean = false,
    ) : HttpURLConnection(URI("https://sync.example/file").toURL()) {
        val requestHeaders = mutableMapOf<String, String>()
        val uploaded = ByteArrayOutputStream()

        override fun disconnect() = Unit

        override fun usingProxy() = false

        override fun connect() = Unit

        override fun getResponseCode() = status

        override fun getHeaderField(name: String): String? =
            when {
                name.equals("ETag", true) -> etag
                name.equals("DAV", true) -> dav
                name.equals("Lock-Token", true) -> lockToken
                else -> null
            }

        override fun getInputStream(): InputStream {
            val source = ByteArrayInputStream(payload)
            if (!interrupted) return source
            return object : FilterInputStream(source) {
                override fun read(
                    bytes: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    val read = super.read(bytes, offset, length)
                    if (read < 0) throw IOException("WebDAV stream disconnected")
                    return read
                }
            }
        }

        override fun getOutputStream() = uploaded

        override fun setRequestProperty(
            key: String,
            value: String,
        ) {
            requestHeaders[key] = value
        }
    }

    @Test
    fun downloadsWithStrongEtagAndLeavesMissingFileAlone() {
        val destination = directory.resolve("backup")
        Files.write(destination, "old".toByteArray())
        val response = Reply(200, "new backup".toByteArray(), "\"v2\"")
        val client = DeviceSyncWebDav("https://sync.example/file", "user", "pass") { response }

        assertEquals(DeviceSyncDownload.Received("\"v2\""), client.download(destination))
        assertContentEquals("new backup".toByteArray(), Files.readAllBytes(destination))

        val absent = Reply(404)
        val missing = DeviceSyncWebDav("https://sync.example/file", "", "") { absent }
        assertEquals(DeviceSyncDownload.Missing, missing.download(destination))
        assertNull(absent.requestHeaders["Authorization"])
        assertContentEquals("new backup".toByteArray(), Files.readAllBytes(destination))
    }

    @Test
    fun onlyExactStrongNotModifiedSkipsTheDownload() {
        val destination = directory.resolve("backup")
        Files.write(destination, "existing".toByteArray())
        val unchanged = Reply(304, etag = "\"old\"")
        val same = DeviceSyncWebDav("https://sync.example/file", "", "") { unchanged }
        assertEquals(DeviceSyncDownload.Unchanged, same.download(destination, "\"old\""))
        assertEquals("\"old\"", unchanged.requestHeaders["If-None-Match"])
        assertContentEquals("existing".toByteArray(), Files.readAllBytes(destination))

        val weak = Reply(304, etag = "W/\"old\"")
        val verified = Reply(200, "replacement".toByteArray(), "\"new\"")
        val replies = ArrayDeque(listOf(weak, verified))
        val fallback = DeviceSyncWebDav("https://sync.example/file", "", "") { replies.removeFirst() }
        assertEquals(DeviceSyncDownload.Received("\"new\""), fallback.download(destination, "\"old\""))
        assertNull(verified.requestHeaders["If-None-Match"])
        assertContentEquals("replacement".toByteArray(), Files.readAllBytes(destination))
    }

    @Test
    fun downloadRequiresStrongEtagAndDoesNotReplaceDestination() {
        val destination = directory.resolve("backup")
        Files.write(destination, "safe".toByteArray())
        val client = DeviceSyncWebDav("https://sync.example/file", "user", "pass") { Reply(200, "payload".toByteArray(), "W/\"weak\"") }

        val error = assertFailsWith<IllegalArgumentException> { client.download(destination) }
        assertTrue(error.message.orEmpty().contains("strong ETag"))
        assertContentEquals("safe".toByteArray(), Files.readAllBytes(destination))
    }

    @Test
    fun interruptedDownloadKeepsThePreviousFileAndDeletesTheTemporaryFile() {
        val destination = directory.resolve("backup")
        val original = "previous backup".encodeToByteArray()
        Files.write(destination, original)
        val response = Reply(200, "truncated response".encodeToByteArray(), etag = "\"v2\"", interrupted = true)
        val client = DeviceSyncWebDav("https://sync.example/file", "", "") { response }
        assertFailsWith<IOException> { client.download(destination) }
        assertContentEquals(original, Files.readAllBytes(destination))
        assertEquals(listOf(destination), Files.list(directory).use { it.toList() })
    }

    @Test
    fun uploadUsesCreateOrCompareAndSwapPreconditions() {
        val source = Files.createTempFile(directory, "webdav-source", ".bin")
        Files.write(source, "backup data".toByteArray())
        val create = Reply(201)
        DeviceSyncWebDav("https://sync.example/file", "user", "pass") { create }.upload(source, null)
        assertEquals("*", create.requestHeaders["If-None-Match"])
        assertContentEquals("backup data".toByteArray(), create.uploaded.toByteArray())

        val update = Reply(204, etag = "\"v3\"")
        val validator = DeviceSyncWebDav("https://sync.example/file", "user", "pass") { update }.upload(source, "\"v2\"")
        assertEquals("\"v3\"", validator)
        assertEquals("\"v2\"", update.requestHeaders["If-Match"])
        assertEquals(null, update.requestHeaders["If-None-Match"])
    }

    @Test
    fun uploadReportsPreconditionFailureAndRejectsInsecureEndpoints() {
        val source: Path = Files.createTempFile(directory, "webdav-source", ".bin")
        val stale = Reply(412)
        val error =
            assertFailsWith<IllegalArgumentException> {
                DeviceSyncWebDav("https://sync.example/file", "user", "pass") { stale }.upload(source, "\"v1\"")
            }
        assertTrue(error.message.orEmpty().contains("changed"))
        assertFailsWith<IllegalArgumentException> { DeviceSyncWebDav("http://sync.example/file", "user", "pass") }
    }

    @Test
    fun existingFileOnClass2ServerIsLockedForConditionalPutAndUnlocked() {
        val source = Files.createTempFile(directory, "webdav-source", ".bin")
        Files.write(source, "backup data".toByteArray())
        val options = Reply(200, dav = "1, 2")
        val lockRequest = mutableListOf<String>()
        val lockClient =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    lockRequest += request.method + " " + request.header("If") + " " + request.header("Lock-Token")
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(if (request.method == "LOCK") 200 else 204)
                        .message("ok")
                        .header("Lock-Token", "<opaquelocktoken:abc>")
                        .build()
                }.build()
        val put = Reply(204)
        val responses = listOf(options, put)
        var nextResponse = 0

        DeviceSyncWebDav("https://sync.example/file", "user", "pass", lockClient) { url ->
            assertEquals("https://sync.example/file", url)
            responses.getOrNull(nextResponse++) ?: throw AssertionError("unexpected connection")
        }.upload(source, "\"v2\"")

        assertEquals(2, nextResponse)
        assertEquals(2, lockRequest.size)
        assertTrue(lockRequest[0].startsWith("LOCK"))
        assertTrue(lockRequest[1].startsWith("UNLOCK"))
        assertEquals("\"v2\"", put.requestHeaders["If-Match"])
        assertEquals("(<opaquelocktoken:abc>)", put.requestHeaders["If"])
    }
}
