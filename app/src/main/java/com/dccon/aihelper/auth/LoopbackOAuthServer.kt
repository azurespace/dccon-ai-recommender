package com.dccon.aihelper.auth

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class OAuthCallbackResult(
    val code: String?,
    val state: String?,
    val issuedClientId: String?,
    val error: String?,
    val errorDescription: String?,
)

class LoopbackOAuthServer(
    private val timeoutMillis: Long = 300_000L,
    private val expectedState: String? = null,
) : Closeable {
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    private val awaiting = AtomicBoolean()
    private var connection: Socket? = null

    val port: Int = server.localPort
    val redirectUri: String = "http://127.0.0.1:$port/auth/callback"

    suspend fun awaitCallback(): OAuthCallbackResult {
        check(awaiting.compareAndSet(false, true))
        return try {
            withTimeout(timeoutMillis) {
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation { close() }
                    Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                        try {
                            continuation.resumeWith(Result.success(use { receiveCallback() }))
                        } catch (exception: Exception) {
                            continuation.resumeWithException(exception)
                        }
                    }
                }
            }
        } finally {
            close()
        }
    }

    @Synchronized
    override fun close() {
        runCatching { server.close() }
        runCatching { connection?.close() }
    }

    private fun receiveCallback(): OAuthCallbackResult {
        while (true) {
            server.accept().use { socket ->
                synchronized(this) {
                    if (server.isClosed) throw IOException("OAuth callback listener is closed")
                    connection = socket
                }
                val callback = try {
                    readCallback(socket)
                } catch (_: IOException) {
                    null
                }
                if (callback != null) return callback
            }
        }
    }

    private fun readCallback(socket: Socket): OAuthCallbackResult? {
        socket.soTimeout = 5_000
        val input = socket.getInputStream().buffered()
        val line = buildString {
            repeat(8_192) {
                val byte = input.read()
                if (byte == -1 || byte == '\n'.code) return@buildString
                append(byte.toChar())
            }
        }.trimEnd('\r')
        val parts = line.split(' ', limit = 3)
        val target = parts.getOrNull(1)
        val url = if (parts.firstOrNull() == "GET" && target?.startsWith("/") == true) {
            ("http://127.0.0.1:$port" + target).toHttpUrlOrNull()
        } else {
            null
        }
        if (url?.encodedPath != "/auth/callback") {
            socket.respond("404 Not Found", "")
            return null
        }
        val result = OAuthCallbackResult(
            code = url.queryParameter("code"),
            state = url.queryParameter("state"),
            issuedClientId = url.queryParameter("client_id"),
            error = url.queryParameter("error"),
            errorDescription = url.queryParameter("error_description"),
        )
        if (expectedState != null && result.state != expectedState) {
            socket.respond("400 Bad Request", callbackPage("로그인 요청을 확인할 수 없습니다."))
            return null
        }
        val message = if (result.error == null && !result.code.isNullOrBlank()) {
            "ChatGPT 로그인이 완료되었습니다. 앱으로 돌아가 주세요."
        } else {
            "ChatGPT 로그인이 완료되지 않았습니다. 앱으로 돌아가 다시 시도해 주세요."
        }
        // The browser may close the connection before reading the response.
        runCatching { socket.respond("200 OK", callbackPage(message)) }
        return result
    }

    private fun callbackPage(message: String): String = """
        <!doctype html>
        <html lang="ko">
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <title>ChatGPT 로그인</title>
          <style>
            body { font: 1rem system-ui; max-width: 32rem; margin: 15vh auto; padding: 1.5rem; }
            a { display: inline-block; padding: .7rem 1rem; background: #175948; color: white;
                border-radius: .5rem; text-decoration: none; }
          </style>
          <p>$message</p>
          <a href="dcconaihelper://oauth/callback">앱으로 돌아가기</a>
        </html>
    """.trimIndent()

    private fun Socket.respond(status: String, content: String) {
        val body = content.toByteArray()
        val headers = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        getOutputStream().apply {
            write(headers.toByteArray())
            write(body)
            flush()
        }
    }
}
