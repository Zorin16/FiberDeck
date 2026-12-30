package app.fiberdeck.router

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

data class HttpResponse(
    val code: Int,
    val headers: Map<String, List<String>>,
    val bodyBytes: ByteArray,
) {
    val body: String by lazy { decodeBody(bodyBytes, header("Content-Type")) }

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    val isRedirect: Boolean get() = code in 300..399 && header("Location") != null

    override fun equals(other: Any?): Boolean =
        other is HttpResponse && code == other.code && bodyBytes.contentEquals(other.bodyBytes)

    override fun hashCode(): Int = 31 * code + bodyBytes.contentHashCode()

    companion object {
        fun decodeBody(bytes: ByteArray, contentType: String?): String {
            val declared = contentType
                ?.substringAfter("charset=", "")
                ?.trim()?.trim('"')?.takeIf { it.isNotEmpty() }
            if (declared != null) {
                runCatching { return String(bytes, Charset.forName(declared)) }
            }
            // Panel pages are UTF-8 on newer firmware, GB2312 on some old
            // builds. Strict-decode UTF-8 first, fall back to GB18030.
            return try {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) {
                runCatching { String(bytes, Charset.forName("GB18030")) }
                    .getOrElse { String(bytes, StandardCharsets.UTF_8) }
            }
        }
    }
}

/**
 * Transport seam so login-flow logic is unit-testable with a fake.
 * [closeAfterResponse] sends `Connection: close` and drops the socket
 * after the response — essential on old single-threaded ONT web
 * servers, which may hold a keep-alive connection (and the whole
 * server) open on responses without Content-Length.
 */
interface PanelTransport {
    fun request(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        retryOnStaleConnection: Boolean = true,
        closeAfterResponse: Boolean = false,
        readTimeoutMs: Int? = null,
    ): HttpResponse

    fun cookieHeader(): String?
    /** Cookie NAMES only (diagnostics; values never leave the jar). */
    fun cookieNames(): List<String> =
        cookieHeader()?.split(';')?.map { it.substringBefore('=').trim() }
            ?.filter { it.isNotEmpty() } ?: emptyList()
    fun setCookie(name: String, value: String)
    fun clearCookies()
    fun close()
}

/**
 * Minimal persistent HTTP/1.1 client over a raw socket.
 *
 * Why not OkHttp: on HG-series panels the one-time login token from
 * /asp/GetRandCount.asp can be bound to the exact TCP connection it was
 * issued on, so token fetch + login POST must travel on one socket.
 * Owning the socket makes that guarantee trivial and keeps the app light.
 * The panel is plain HTTP on the LAN; no TLS is involved.
 *
 * Not thread-safe by design: RouterClient serializes every call.
 */
class RouterHttp(
    private val host: String,
    private val port: Int = 80,
    private val connectTimeoutMs: Int = 4_000,
    private val readTimeoutMs: Int = 8_000,
) : PanelTransport {
    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private val cookies = LinkedHashMap<String, String>()

    /** Hard deadline for the in-flight response, trickle-proof. */
    private var responseDeadlineMs: Long = Long.MAX_VALUE

    val isConnected: Boolean get() = socket?.let { it.isConnected && !it.isClosed } == true

    override fun cookieHeader(): String? =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }.takeIf { it.isNotEmpty() }

    override fun cookieNames(): List<String> = cookies.keys.toList()

    override fun setCookie(name: String, value: String) {
        cookies[name] = value
    }

    override fun clearCookies() = cookies.clear()

    override fun close() {
        runCatching { socket?.close() }
        socket = null
        input = null
    }

    private fun ensureSocket(): Socket {
        socket?.let { if (it.isConnected && !it.isClosed) return it }
        close()
        val s = Socket()
        s.tcpNoDelay = true
        s.soTimeout = readTimeoutMs
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        socket = s
        input = BufferedInputStream(s.getInputStream(), 16 * 1024)
        return s
    }

    /**
     * Sends one request on the current connection (opening it if needed).
     * If the connection turns out to be stale (panel closed it between
     * requests), [retryOnStaleConnection] reconnects and resends once —
     * callers must disable that for the login POST, whose token is bound
     * to the connection that fetched it.
     */
    override fun request(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray?,
        retryOnStaleConnection: Boolean,
        closeAfterResponse: Boolean,
        readTimeoutMs: Int?,
    ): HttpResponse {
        val wasConnected = isConnected
        try {
            return doRequest(method, path, headers, body, closeAfterResponse, readTimeoutMs)
        } catch (e: IOException) {
            close()
            if (retryOnStaleConnection && wasConnected) {
                return doRequest(method, path, headers, body, closeAfterResponse, readTimeoutMs)
            }
            throw e
        }
    }

    private fun doRequest(
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray?,
        closeAfterResponse: Boolean,
        readTimeoutOverrideMs: Int?,
    ): HttpResponse {
        val s = ensureSocket()
        val effectiveReadTimeout = readTimeoutOverrideMs ?: readTimeoutMs
        s.soTimeout = effectiveReadTimeout
        // Overall bound, not just per-read idle: a response trickling
        // forever (or a keep-alive body with no length) must end.
        responseDeadlineMs = System.currentTimeMillis() +
            maxOf(effectiveReadTimeout * 2L, effectiveReadTimeout + 4_000L)
        val out = s.getOutputStream()
        val head = StringBuilder()
        head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
        head.append("Host: ").append(host).append("\r\n")
        head.append("User-Agent: Mozilla/5.0 (Linux; Android) FiberDeck\r\n")
        head.append("Accept: text/html,application/xhtml+xml,*/*\r\n")
        head.append("Accept-Language: en-US,en;q=0.9\r\n")
        head.append(
            if (closeAfterResponse) "Connection: close\r\n"
            else "Connection: keep-alive\r\n",
        )
        cookieHeader()?.let { head.append("Cookie: ").append(it).append("\r\n") }
        for ((k, v) in headers) head.append(k).append(": ").append(v).append("\r\n")
        if (body != null) {
            head.append("Content-Length: ").append(body.size).append("\r\n")
        }
        head.append("\r\n")
        out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
        if (body != null) out.write(body)
        out.flush()
        val response = readResponse()
        if (closeAfterResponse) close()
        return response
    }

    private fun checkDeadline() {
        if (System.currentTimeMillis() > responseDeadlineMs) {
            throw java.net.SocketTimeoutException("Response deadline exceeded")
        }
    }

    private fun readResponse(): HttpResponse {
        val inp = input ?: throw IOException("No connection")
        val statusLine = readLine(inp) ?: throw IOException("Empty response from router")
        val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw IOException("Malformed status line: $statusLine")
        val headers = LinkedHashMap<String, MutableList<String>>()
        while (true) {
            val line = readLine(inp) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers.getOrPut(line.substring(0, idx).trim()) { mutableListOf() }
                    .add(line.substring(idx + 1).trim())
            }
        }
        headers.entries
            .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
            .flatMap { it.value }
            .forEach { storeCookie(it) }

        val transferEncoding = headers.entries
            .firstOrNull { it.key.equals("Transfer-Encoding", true) }?.value?.firstOrNull()
        val contentLength = headers.entries
            .firstOrNull { it.key.equals("Content-Length", true) }?.value?.firstOrNull()
            ?.toLongOrNull()
        val connectionClose = headers.entries
            .firstOrNull { it.key.equals("Connection", true) }?.value?.firstOrNull()
            ?.contains("close", ignoreCase = true) == true

        val body: ByteArray = when {
            code == 204 || code == 304 -> ByteArray(0)
            transferEncoding?.contains("chunked", ignoreCase = true) == true -> readChunked(inp)
            contentLength != null -> readExactly(inp, contentLength)
            else -> readUntilClose(inp)
        }
        if (connectionClose || (contentLength == null &&
                transferEncoding?.contains("chunked", true) != true)
        ) {
            close()
        }
        return HttpResponse(code, headers, body)
    }

    private fun storeCookie(setCookie: String) {
        val pair = setCookie.substringBefore(';').trim()
        val idx = pair.indexOf('=')
        if (idx > 0) cookies[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
    }

    private fun readLine(inp: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream(256)
        var prev = -1
        while (true) {
            checkDeadline()
            val b = inp.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val end = if (prev == '\r'.code) bytes.size - 1 else bytes.size
                return String(bytes, 0, maxOf(end, 0), StandardCharsets.ISO_8859_1)
            }
            buf.write(b)
            prev = b
            if (buf.size() > 64 * 1024) throw IOException("Header line too long")
        }
    }

    private fun readExactly(inp: BufferedInputStream, length: Long): ByteArray {
        val out = ByteArrayOutputStream(minOf(length, 1 shl 20).toInt())
        val buf = ByteArray(16 * 1024)
        var remaining = length
        while (remaining > 0) {
            checkDeadline()
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n == -1) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    private fun readChunked(inp: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(inp)?.trim() ?: break
            val size = sizeLine.substringBefore(';').toIntOrNull(16) ?: break
            if (size == 0) {
                // Trailer headers end with a blank line.
                while (true) {
                    val trailer = readLine(inp)
                    if (trailer.isNullOrEmpty()) break
                }
                break
            }
            out.write(readExactly(inp, size.toLong()))
            readLine(inp) // CRLF after chunk
        }
        return out.toByteArray()
    }

    private fun readUntilClose(inp: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            checkDeadline()
            val n = inp.read(buf)
            if (n == -1) break
            out.write(buf, 0, n)
            if (out.size() > 8 * 1024 * 1024) break
        }
        return out.toByteArray()
    }
}
