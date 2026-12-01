package com.shuangpin.ime.voice

import com.shuangpin.engine.VolcAsrProtocol
import com.shuangpin.engine.VolcWsClient
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 火山方舟 Agent Plan 的语音识别引擎。
 *
 * ## 为什么不复用 [HttpAsrEngine]
 *
 * Agent Plan 的语音识别**没有 HTTP 接口**（只有 WebSocket 的
 * `bigmodel_async` / `bigmodel_nostream`），鉴权也不是 `Authorization: Bearer`，
 * 而是三个自定义头：`X-Api-Key`、`X-Api-Resource-Id`、`X-Api-Request-Id`。
 * 帧格式是火山自己的二进制协议，见 [VolcAsrProtocol]。
 *
 * ## 两种模式
 *
 * - **流式（默认，`streaming = true`）**：录音时就建连，边录边按 100 ms 发帧，
 *   服务端的累积文本通过 [onPartial] 回调出去。输入法把这些字写进**预编辑区**，
 *   用户边说边看到字；松手后发结束帧，拿到最终结果再定稿。
 * - **一次性（`streaming = false`）**：录完再建连，整段 PCM 按 200 ms 分块发完，
 *   统一返回。准确率略高，但必须说完才有字。
 *
 * 流式的端点由 [VolcAsrProtocol.endpointFor] 自动换成 `bigmodel_async`，
 * 用户设置页里的地址不用改。
 *
 * ## 线程模型
 *
 * ```
 * 录音线程 ──feed()──► 有界队列 ──► 发送线程（建连、发帧）
 *                                      │
 *                                      └──► 读线程（收中间结果/最终结果）
 * ```
 *
 * 发送线程和读线程是分开的：双流端点会边收音频边推结果，同一个线程既发又读
 * 会互相堵住。队列有界，满了丢最老的一块——**录音回调绝不能被网络拖住**。
 */
class VolcAsrEngine(
    private val config: AsrConfig,
    private val onResult: (AsrResult) -> Unit,
    /** 流式中间结果（累积文本，每次是整句的最新版本）。 */
    private val onPartial: (String) -> Unit = {},
) : AsrEngine {

    private val streaming = config.streaming

    /** 非流式模式攒音频用。 */
    private val buffer = ByteArrayOutputStream()

    /** 流式模式的音频块队列。 */
    private val queue = LinkedBlockingQueue<ByteArray>(QUEUE_CAPACITY)

    private val started = AtomicBoolean(false)
    private val done = AtomicBoolean(false)

    @Volatile
    private var cancelled = false

    @Volatile
    private var finishing = false

    @Volatile
    private var client: VolcWsClient? = null

    /** 最后一次拿到的累积文本；网络断了的时候用它兜底。 */
    @Volatile
    private var partialText: String? = null

    /** 一共录了多少字节（判「说得太短」用）。 */
    @Volatile
    private var totalBytes = 0

    override fun feed(pcm: ByteArray, length: Int) {
        if (cancelled || length <= 0) return
        totalBytes += length

        if (!streaming) {
            synchronized(buffer) { buffer.write(pcm, 0, length) }
            return
        }

        // 第一块数据到达时才建连：用户按下空格但一直没出声，不用白连一次。
        if (started.compareAndSet(false, true)) {
            Thread({ streamSendLoop() }, "shuangpin-volc-send").apply { isDaemon = true }.start()
        }
        enqueue(if (length == pcm.size) pcm.copyOf() else pcm.copyOf(length))
    }

    override fun finish() {
        if (cancelled) return
        if (totalBytes < MIN_AUDIO_BYTES) {
            fail("说得太短了，按住多说一会儿")
            return
        }
        if (streaming) {
            if (!started.get()) {
                fail("说得太短了，按住多说一会儿")
                return
            }
            finishing = true
            queue.offer(END_OF_AUDIO)
        } else {
            finishBatch()
        }
    }

    /**
     * 连通性自检：发 0.5 秒静音过去。
     *
     * 走一次性的那条链路（不管流式开关开没开），能跑完整套
     * 「建连 → 首包 → 音频帧 → 结束帧 → 收结果」就说明端点、key、资源 ID、帧格式全对。
     *
     * @param onDone 收到 null = 通了；收到字符串 = 不通的原因
     */
    fun testConnection(onDone: (String?) -> Unit) {
        Thread({
            try {
                recognize(ByteArray(SILENCE_BYTES), streaming = false)
                onDone(null)
            } catch (t: Throwable) {
                onDone(friendly(t.message ?: t.javaClass.simpleName))
            }
        }, "shuangpin-volc-test").apply { isDaemon = true }.start()
    }

    override fun cancel() {
        cancelled = true
        synchronized(buffer) { buffer.reset() }
        queue.clear()
        // 唤醒可能正堵在 take() 上的发送线程
        queue.offer(END_OF_AUDIO)
        closeClient()
    }

    // ------------------------------------------------------------------
    // 流式
    // ------------------------------------------------------------------

    private fun streamSendLoop() {
        try {
            val c = newClient(streaming = true)
            client = c
            c.connect()
            c.sendBinary(
                VolcAsrProtocol.fullClientRequest(
                    VolcAsrProtocol.FIRST_SEQUENCE,
                    VolcAsrProtocol.requestJson(config.language),
                )
            )

            // 读线程必须先起：音频发到一半结果就会回来，没人读会把缓冲区堵满。
            Thread({ readLoop(c) }, "shuangpin-volc-read").apply { isDaemon = true }.start()

            var sequence = VolcAsrProtocol.FIRST_SEQUENCE + 1
            var carry = ByteArray(0)
            while (true) {
                val chunk = queue.take()
                if (chunk.isEmpty()) break            // END_OF_AUDIO
                if (cancelled) return
                carry = concat(carry, chunk)
                // 永远留一块在手里：最后一块必须带「结束」标志，不能先发完再补空帧
                while (carry.size > VolcAsrProtocol.STREAM_SEGMENT_BYTES) {
                    val head = carry.copyOfRange(0, VolcAsrProtocol.STREAM_SEGMENT_BYTES)
                    carry = carry.copyOfRange(VolcAsrProtocol.STREAM_SEGMENT_BYTES, carry.size)
                    c.sendBinary(
                        VolcAsrProtocol.audioChunk(sequence++, head, isLast = false)
                    )
                }
            }
            if (cancelled) return
            c.sendBinary(VolcAsrProtocol.audioChunk(sequence, carry, isLast = true))
        } catch (t: Throwable) {
            if (!cancelled) {
                // 发送到一半断了：已经出来的字尽量留住，别让用户白说
                val partial = partialText
                if (!partial.isNullOrBlank()) succeed(partial) else fail(friendly(t.message ?: t.javaClass.simpleName))
            }
            closeClient()
        }
    }

    private fun readLoop(c: VolcWsClient) {
        try {
            while (!cancelled) {
                val response = VolcAsrProtocol.parse(c.readBinary())
                if (response.isError) {
                    val partial = partialText
                    if (!partial.isNullOrBlank()) {
                        succeed(partial)
                    } else {
                        fail(VolcAsrProtocol.errorFrom(response))
                    }
                    return
                }
                VolcAsrProtocol.textFrom(response)?.let { text ->
                    partialText = text
                    onPartial(text)
                }
                if (response.isFinal) {
                    succeed(VolcAsrProtocol.textFrom(response) ?: partialText.orEmpty())
                    return
                }
            }
        } catch (t: Throwable) {
            if (cancelled) return
            val partial = partialText
            if (!partial.isNullOrBlank()) {
                succeed(partial)
            } else {
                fail(friendly(t.message ?: t.javaClass.simpleName))
            }
        }
    }

    // ------------------------------------------------------------------
    // 一次性
    // ------------------------------------------------------------------

    private fun finishBatch() {
        val audio = synchronized(buffer) { buffer.toByteArray() }
        if (audio.size < MIN_AUDIO_BYTES) {
            onResult(AsrResult(error = "说得太短了，按住多说一会儿"))
            return
        }
        Thread({
            try {
                if (cancelled) return@Thread
                val text = recognize(audio, streaming = false)
                if (cancelled) return@Thread
                if (text.isNullOrBlank()) {
                    onResult(AsrResult(error = "没听清，再说一遍试试"))
                } else {
                    onResult(AsrResult(text = text))
                }
            } catch (t: Throwable) {
                if (!cancelled) {
                    onResult(AsrResult(error = friendly(t.message ?: t.javaClass.simpleName)))
                }
            }
        }, "shuangpin-volc-asr").apply { isDaemon = true }.start()
    }

    /** 一次性走完整条链路。 */
    private fun recognize(audio: ByteArray, streaming: Boolean): String? {
        val c = newClient(streaming)
        client = c
        try {
            c.connect()
            c.sendBinary(
                VolcAsrProtocol.fullClientRequest(
                    VolcAsrProtocol.FIRST_SEQUENCE,
                    VolcAsrProtocol.requestJson(config.language),
                )
            )

            var sequence = VolcAsrProtocol.FIRST_SEQUENCE + 1
            val chunkSize = if (streaming) {
                VolcAsrProtocol.STREAM_SEGMENT_BYTES
            } else {
                VolcAsrProtocol.SEGMENT_BYTES
            }
            val chunks = VolcAsrProtocol.segments(audio, chunkSize)
            for ((index, chunk) in chunks.withIndex()) {
                c.sendBinary(
                    VolcAsrProtocol.audioChunk(
                        sequence = sequence,
                        pcm = chunk,
                        isLast = index == chunks.lastIndex,
                    )
                )
                sequence++
            }

            var text: String? = null
            while (true) {
                val response = VolcAsrProtocol.parse(c.readBinary())
                if (response.isError) {
                    throw IllegalStateException(VolcAsrProtocol.errorFrom(response))
                }
                VolcAsrProtocol.textFrom(response)?.let { text = it }
                if (response.isFinal) return text
            }
        } finally {
            try {
                c.close()
            } catch (_: Throwable) {
            }
            if (client === c) client = null
        }
    }

    // ------------------------------------------------------------------
    // 收尾与工具
    // ------------------------------------------------------------------

    private fun succeed(text: String) {
        if (!done.compareAndSet(false, true)) return
        closeClient()
        if (cancelled) return
        if (text.isBlank()) {
            onResult(AsrResult(error = "没听清，再说一遍试试"))
        } else {
            onResult(AsrResult(text = text))
        }
    }

    private fun fail(message: String) {
        if (!done.compareAndSet(false, true)) return
        // 发送线程可能还堵在 take() 上：给它一个结束标记，别留一个僵尸线程
        queue.clear()
        queue.offer(END_OF_AUDIO)
        closeClient()
        if (cancelled) return
        onResult(AsrResult(error = message))
    }

    private fun closeClient() {
        try {
            client?.close()
        } catch (_: Throwable) {
        }
        client = null
    }

    /** 队列满了就丢最老的一块：宁可丢一点音频，也不能卡住录音回调。 */
    private fun enqueue(chunk: ByteArray) {
        while (!queue.offer(chunk)) {
            queue.poll()
        }
    }

    private fun concat(a: ByteArray, b: ByteArray): ByteArray = when {
        a.isEmpty() -> b
        b.isEmpty() -> a
        else -> ByteArray(a.size + b.size).also {
            System.arraycopy(a, 0, it, 0, a.size)
            System.arraycopy(b, 0, it, a.size, b.size)
        }
    }

    private fun newClient(streaming: Boolean): VolcWsClient {
        if (config.apiKey.isBlank()) {
            throw IllegalStateException("没填 Agent Plan 的专属 API Key")
        }
        val endpoint = VolcAsrProtocol.endpointFor(config.endpoint, streaming)
        val (host, path) = VolcWsClient.splitUrl(endpoint)
            ?: throw IllegalStateException(
                "端点要以 wss:// 开头。Agent Plan 的语音地址是 " +
                    VolcAsrProtocol.DEFAULT_ENDPOINT
            )
        return VolcWsClient(
            host = host,
            path = path,
            headers = authHeaders(),
            readTimeoutMs = READ_TIMEOUT_MS,
        )
    }

    /**
     * 火山的鉴权头。
     *
     * `X-Api-Sequence: -1` 是官方示例里的固定值；`X-Api-Connect-Id` 和
     * `X-Api-Request-Id` 各要一个 UUID，排查问题时官方会要这两个 id。
     */
    private fun authHeaders(): Map<String, String> {
        val id = UUID.randomUUID().toString()
        return mapOf(
            "X-Api-Key" to config.apiKey,
            "X-Api-Resource-Id" to config.resourceId.ifBlank { VolcAsrProtocol.RESOURCE_ID },
            "X-Api-Request-Id" to id,
            "X-Api-Connect-Id" to id,
            "X-Api-Sequence" to "-1",
        )
    }

    /**
     * 把服务端的英文报错翻译成「用户下一步该做什么」。
     *
     * 这几个错误几乎都是配置问题，不是服务坏了。
     */
    private fun friendly(message: String): String = when {
        message.contains("45000030") ||
            message.contains("AgentPlanDeductNotEnabled", ignoreCase = true) ->
            "Agent Plan 套餐里没开语音模型抵扣——去方舟控制台的 Agent Plan 页面，" +
                "把 doubao-seed-asr-2.0 的抵扣打开（报错 45000030）"

        message.contains("401") || message.contains("403") ->
            "这个端点只认 Agent Plan 的专属 API Key（不是方舟普通 key），" +
                "资源 ID 也要是 ${VolcAsrProtocol.RESOURCE_ID}"

        message.contains("404") ->
            "端点地址不对，应该是以 /api/v3/plan/sauc/ 开头的那两个"

        else -> message
    }

    companion object {
        /** 少于这个字节数就当「没说话」（约 0.1 秒）。 */
        private const val MIN_AUDIO_BYTES = 3200

        /** 自检用的静音长度：0.5 秒。 */
        private const val SILENCE_BYTES = 16000

        /**
         * 音频队列容量：64 块 ≈ 6.4 秒（100 ms 一块）。
         *
         * 网络正常时队列几乎是空的；这个上限只是防止网络停了以后内存无限涨。
         */
        private const val QUEUE_CAPACITY = 64

        /** 松手后等服务端最终结果的兜底超时。 */
        private const val READ_TIMEOUT_MS = 30_000

        /** 队列里的结束标记（正常音频块不会是空数组）。 */
        private val END_OF_AUDIO = ByteArray(0)
    }
}
