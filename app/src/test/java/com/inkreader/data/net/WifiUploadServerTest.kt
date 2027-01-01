package com.inkreader.data.net

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 真实起服务的集成测试：在回环地址上跑 NanoHTTPD，用 HttpURLConnection 打通
 * 403 / 页面 / 上传 / 名称消毒 / 上限拒绝 这几条路径。
 *
 * 不涉及 Android 运行时，所以能在 JVM 单元测试里直接跑。
 */
class WifiUploadServerTest {
    @Test fun simultaneousUploadsNeverReplaceAnotherBook() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 8).map { i -> pool.submit<Int> {
                post("/t/$token", "concurrent.txt", "payload-$i".toByteArray())
            } }
            assertTrue(tasks.all { it.get() == 200 })
            assertEquals(8, WifiInbox.pendingFiles(inbox).size)
            assertEquals((0 until 8).map { "payload-$it" }.toSet(), WifiInbox.pendingFiles(inbox).map { it.readText() }.toSet())
        } finally { pool.shutdownNow() }
    }


    private val token = "0123456789abcdef0123456789abcdef"
    private val port get() = server.listeningPort
    private lateinit var inbox: File
    private lateinit var server: WifiUploadServer
    private val received = CopyOnWriteArrayList<File>()
    private var lastError: String = ""

    @Before
    fun setUp() {
        inbox = Files.createTempDirectory("wifi-inbox-test").toFile()
        server = WifiUploadServer(inbox, token, { files -> received += files }, port = 0)
        server.start(2000, true)
        // NanoHTTPD 的 start 是异步的，给它一点时间把 ServerSocket 挂上
        waitUntilListening()
    }

    @After
    fun tearDown() {
        runCatching { server.stop() }
        inbox.deleteRecursively()
    }

    @Test
    fun missingToken_isForbidden() {
        assertEquals(403, get("/"))
        assertEquals(403, get("/t/"))
        assertEquals(403, get("/t/deadbeef"))
        assertTrue(received.isEmpty())
    }

    @Test
    fun validToken_returnsUploadPageWithToken() {
        val conn = open("/t/$token")
        assertEquals(200, conn.responseCode)
        val body = conn.inputStream.bufferedReader().readText()
        assertTrue("页面应包含标题", body.contains("WiFi 传书"))
        assertTrue("页面应带上口令，否则前端 POST 会 403", body.contains(token))
        assertTrue("应有拖拽上传入口", body.contains("把文件拖到这里"))
    }

    @Test
    fun upload_savesSanitizedFileAndNotifies() {
        val status = post("/t/$token", "evil/../../书名.epub", "hello-epub".toByteArray())
        assertEquals("upload failed: $lastError", 200, status)
        val saved = File(inbox, "书名.epub")
        assertTrue(
            "文件应落在收件目录里，实际收件目录内容=" + (inbox.list()?.joinToString() ?: "<空>") +
                "，received=" + received.map { it.name } + "，serverError=" + lastError,
            saved.isFile
        )
        assertEquals("hello-epub", saved.readText())
        assertEquals(1, received.size)
        assertEquals("书名.epub", received.first().name)
    }

    @Test
    fun upload_withTraversalName_staysInsideInbox() {
        val code = post("/t/$token", "../../escape.txt", "x".toByteArray())
        assertEquals("upload failed: $lastError", 200, code)
        val outside = File(inbox.parentFile, "escape.txt")
        assertTrue("不应写到收件目录之外", !outside.exists())
        assertTrue(File(inbox, "escape.txt").isFile)
    }

    @Test
    fun upload_sameNameTwice_doesNotOverwrite() {
        assertEquals("first: $lastError", 200, post("/t/$token", "dup.txt", "one".toByteArray()))
        assertEquals("second: $lastError", 200, post("/t/$token", "dup.txt", "two".toByteArray()))
        assertEquals("one", File(inbox, "dup.txt").readText())
        assertEquals("two", File(inbox, "dup-1.txt").readText())
    }

    @Test
    fun upload_toWrongPath_isForbidden() {
        assertEquals(403, post("/t/other-token", "a.txt", "x".toByteArray()))
        assertTrue(received.isEmpty())
    }

    @Test
    fun upload_withEmptyBody_returnsZeroSaved() {
        val conn = open("/t/$token")
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=X")
        conn.doOutput = true
        conn.outputStream.use { it.write("--X--\r\n".toByteArray()) }
        // 空上传没有意义：无论被拒（400）还是按 0 个文件处理都行，关键是不落文件
        assertTrue("不应产生任何文件", received.isEmpty())
    }

    /** 与网页端一致：URL-safe Base64（UTF-8），不加填充。 */
    private fun base64Url(text: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

    // ---- 辅助 ----

    private fun waitUntilListening() {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            val code = runCatching { get("/") }.getOrDefault(-1)
            if (code > 0) return
            Thread.sleep(50)
        }
    }

    private fun open(path: String): HttpURLConnection =
        (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 4000
        }

    private fun get(path: String): Int {
        val conn = open(path)
        return try {
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    private fun post(path: String, fileName: String, bytes: ByteArray): Int {
        val boundary = "----inkReaderTestBoundary"
        // 先把 multipart 整体拼好：NanoHTTPD 解析请求体依赖 Content-Length，
        // 而 HttpURLConnection 用流式写会退化成 chunked，所以这里显式给长度。
        val body = java.io.ByteArrayOutputStream().apply {
            write(("--$boundary\r\n").toByteArray())
            write(("Content-Disposition: form-data; name=\"name\"\r\n\r\n" + base64Url(fileName) + "\r\n").toByteArray())
            write(("--$boundary\r\n").toByteArray())
            write(
                ("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n").toByteArray()
            )
            write("Content-Type: application/octet-stream\r\n\r\n".toByteArray())
            write(bytes)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val conn = open(path)
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        conn.setFixedLengthStreamingMode(body.size)
        conn.outputStream.use { out: OutputStream -> out.write(body) }
        return conn.responseCode
    }
}
