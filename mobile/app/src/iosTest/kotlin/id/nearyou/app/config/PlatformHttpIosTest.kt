package id.nearyou.app.config

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.Foundation.NSURL
import platform.Foundation.NSURLCache
import platform.Foundation.NSURLRequest
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.recv
import platform.posix.send
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** [httpClientEngine] against a real local server and the system's real `NSURLCache`. */
@OptIn(ExperimentalForeignApi::class)
class PlatformHttpIosTest {
    @Test
    fun an_api_response_is_not_kept_in_the_system_cache() =
        runBlocking {
            val server = LocalServer()
            try {
                val ours = "http://127.0.0.1:${server.port}/ours"
                val control = "http://127.0.0.1:${server.port}/control"
                launch(Dispatchers.Default) { repeat(2) { server.answerOne() } }

                assertEquals("{}", httpClientEngine().fetch(ours))
                assertEquals("{}", Darwin.create().fetch(control))

                // The system stores in the background. Once the later response of a default engine is
                // there, the earlier one would be there too.
                withTimeout(10.seconds) { while (cached(control) == null) delay(50.milliseconds) }
                assertNull(cached(ours))
            } finally {
                server.stop()
            }
        }

    private suspend fun HttpClientEngine.fetch(url: String): String {
        val client = HttpClient(this)
        return withTimeout(10.seconds) { client.get(url).bodyAsText() }.also {
            client.close()
            close()
        }
    }

    private fun cached(url: String) = NSURLCache.sharedURLCache.cachedResponseForRequest(NSURLRequest(uRL = NSURL(string = url)))

    /** Answers one request at a time with a response that a cache may keep. */
    private class LocalServer {
        private val listener = socket(AF_INET, SOCK_STREAM, 0)

        val port: Int =
            memScoped {
                val address = alloc<sockaddr_in>()
                address.sin_family = AF_INET.convert()
                address.sin_addr.s_addr = 0x0100007Fu // 127.0.0.1 in network byte order
                check(bind(listener, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0)
                check(listen(listener, 2) == 0)
                val size = alloc<socklen_tVar>()
                size.value = sizeOf<sockaddr_in>().convert()
                check(getsockname(listener, address.ptr.reinterpret(), size.ptr) == 0)
                val networkOrder = address.sin_port.toInt()
                ((networkOrder and 0xFF) shl 8) or (networkOrder shr 8)
            }

        fun answerOne() {
            val connection = accept(listener, null, null)
            ByteArray(4096).usePinned { recv(connection, it.addressOf(0), 4096.convert(), 0) }
            val answer =
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n" +
                    "Cache-Control: max-age=60\r\nConnection: close\r\n\r\n{}"
            val bytes = answer.encodeToByteArray()
            bytes.usePinned { send(connection, it.addressOf(0), bytes.size.convert(), 0) }
            close(connection)
        }

        fun stop() {
            close(listener)
        }
    }
}
