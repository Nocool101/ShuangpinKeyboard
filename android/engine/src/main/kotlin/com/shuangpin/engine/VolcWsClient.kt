package com.shuangpin.engine

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.Random
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 最小可用的 WebSocket 客户端（只做这个项目需要的那点事）。
 *
 * ## 为什么自己写
 *
 * 项目里的网络层一直刻意零依赖（[HttpAsrEngine] 用 `HttpURLConnection`、
 * 引擎层连 Gson 都没引）。语音识别只需要「连一次、发几帧、读几帧、断开」，
 * 引 OkHttp 等于为一个短连接加一整个 HTTP 栈。
 *
 * 只实现：客户端握手、二进制帧收发、ping→pong、close。
 * 不支持：文本帧（忽略）、分片重组（服务端不会把一帧 JSON 拆开发）、代理。
 *
 * ## 失败时的信息
 *
 * 握手阶段的 4xx 会被原样抛出来（body 一起带上）；
 * 服务端返回的 `X-Tt-Logid` 留在 [logId] 里——这个火山排查问题时要。
 */
class VolcWsClient(
    private val host: String,
    private val path: String,
    private val headers: Map<String, String> = emptyMap(),
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) : Closeable {

    /** 服务端返回的 `X-Tt-Logid`，出错时给用户看。 */
    @Volatile
    var logId: String? = null
        private set

    private var socket: Socket? = null
    private var sslSocket: SSLSocket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private val random = Random()

    /**
     * 建连并完成握手。
     *
     * @throws IOException 网络不通
     * @throws IllegalStateException 握手被拒（401/403 之类，body 会带上）
     */
    fun connect() {
        val raw = Socket()
        raw.connect(InetSocketAddress(host, PORT), connectTimeoutMs)
        raw.soTimeout = readTimeoutMs
        socket = raw

        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        // 三个布尔位里的第三个：autoclose。用 createSocket(Socket, host, port, true)
        // 而不是 createSocket(host, port)，是为了让 Conscrypt 拿到 host 做 SNI。
        val ssl = factory.createSocket(raw, host, PORT, true) as SSLSocket
        ssl.soTimeout = readTimeoutMs
        sslSocket = ssl
        ssl.startHandshake()

        val ins = DataInputStream(BufferedInputStream(ssl.inputStream))
        input = ins
        output = ssl.outputStream

        val wsKey = Base64.getEncoder().encodeToString(ByteArray(16).also { random.nextBytes(it) })
        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            for ((name, value) in headers) {
                append(name).append(": ").append(value.replace("\r", "").replace("\n", ""))
                    .append("\r\n")
            }
            append("\r\n")
        }
        output!!.write(request.toByteArray(Charsets.UTF_8))
        output!!.flush()

        val head = readHeader(ins)
        val status = head.lineSequence().firstOrNull() ?: ""
        head.lineSequence().forEach { line ->
            if (line.startsWith("X-Tt-Logid:", ignoreCase = true)) {
                logId = line.substringAfter(':').trim()
            }
        }
        if (!status.contains("101")) {
            val body = drainBody(head)
            throw IllegalStateException(
                "握手失败：$status${if (body.isNotBlank()) "，$body" else ""}"
            )
        }
        val accept = head.lineSequence()
            .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        val expected = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1")
                .digest((wsKey + WEBSOCKET_GUID).toByteArray(Charsets.UTF_8))
        )
        if (accept != null && accept != expected) {
            throw IllegalStateException("握手失败：Sec-WebSocket-Accept 对不上")
        }
    }

    /** 发一帧二进制消息。 */
    fun sendBinary(payload: ByteArray) = sendFrame(OPCODE_BINARY, payload)

    /**
     * 读下一帧二进制消息（控制帧自动处理）。
     *
     * @return 载荷；服务端主动关闭时抛 [IOException]
     */
    fun readBinary(): ByteArray {
        while (true) {
            val b0 = input!!.readUnsignedByte()
            val b1 = input!!.readUnsignedByte()
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var length = b1 and 0x7F
            if (length == 126) {
                length = input!!.readUnsignedShort()
            } else if (length == 127) {
                // 服务端帧不会到 GB 级；超过 int 就直接当异常。
                val longLen = input!!.readLong()
                if (longLen > Int.MAX_VALUE) throw IOException("帧太大：$longLen")
                length = longLen.toInt()
            }
            val mask = if (masked) ByteArray(4).also { input!!.readFully(it) } else null
            val payload = ByteArray(length)
            input!!.readFully(payload)
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }
            when (opcode) {
                OPCODE_PING -> sendFrame(OPCODE_PONG, payload)
                OPCODE_PONG -> Unit
                OPCODE_CLOSE -> throw IOException("服务端关闭了连接")
                OPCODE_BINARY -> return payload
                // 文本帧和分片续帧都不用：这个端点只回二进制 JSON。
                else -> Unit
            }
        }
    }

    override fun close() {
        try {
            if (output != null) sendFrame(OPCODE_CLOSE, ByteArray(0))
        } catch (_: Throwable) {
            // 已经断了就算了
        }
        try {
            sslSocket?.close()
        } catch (_: Throwable) {
        }
        try {
            socket?.close()
        } catch (_: Throwable) {
        }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val out = output ?: throw IOException("连接还没建立")
        val mask = ByteArray(4).also { random.nextBytes(it) }
        val header = ByteArrayOutputStream(12)
        header.write(0x80 or opcode)                       // FIN=1
        when {
            payload.size < 126 -> header.write(0x80 or payload.size)
            payload.size < 65536 -> {
                header.write(0x80 or 126)
                header.write((payload.size shr 8) and 0xFF)
                header.write(payload.size and 0xFF)
            }
            else -> {
                header.write(0x80 or 127)
                for (shift in intArrayOf(56, 48, 40, 32, 24, 16, 8, 0)) {
                    header.write((payload.size.toLong() shr shift).toInt() and 0xFF)
                }
            }
        }
        header.write(mask)
        out.write(header.toByteArray())
        val masked = ByteArray(payload.size)
        for (i in payload.indices) {
            masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        out.write(masked)
        out.flush()
    }

    /** 读到 `\r\n\r\n` 为止。 */
    private fun readHeader(ins: InputStream): String {
        val buffer = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = ins.read()
            if (b < 0) throw IOException("连接被提前关闭")
            buffer.write(b)
            matched = when {
                b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                else -> if (b == '\r'.code) 1 else 0
            }
        }
        return buffer.toString(Charsets.UTF_8.name())
    }

    /** 握手失败时尽量把服务端的错误说明读出来。 */
    private fun drainBody(head: String): String {
        val contentLength = head.lineSequence()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull()
            ?: 0
        if (contentLength <= 0) return ""
        return try {
            val body = ByteArray(contentLength.coerceAtMost(4096))
            input!!.readFully(body)
            String(body, Charsets.UTF_8).trim()
        } catch (_: Throwable) {
            ""
        }
    }

    /** 从 `wss://host/path` 里拆出 host 和 path。 */
    companion object {
        private const val PORT = 443
        private const val OPCODE_BINARY = 0x2
        private const val OPCODE_CLOSE = 0x8
        private const val OPCODE_PING = 0x9
        private const val OPCODE_PONG = 0xA
        private const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /**
         * 把 `wss://openspeech.bytedance.com/api/v3/...` 拆成 host + path。
         *
         * @return host 与 path（永远以 `/` 开头）；地址不是 wss 时返回 null
         */
        fun splitUrl(url: String): Pair<String, String>? {
            if (!url.startsWith("wss://", ignoreCase = true)) return null
            val rest = url.substring("wss://".length)
            val slash = rest.indexOf('/')
            val host = (if (slash < 0) rest else rest.substring(0, slash)).substringBefore(':')
            val path = if (slash < 0) "/" else rest.substring(slash)
            if (host.isBlank()) return null
            return host to path
        }
    }
}
