package com.shuangpin.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 火山方舟 Agent Plan 的语音识别协议（二进制帧 + gzip JSON）。
 *
 * ## 为什么不能复用 [AsrProtocol]
 *
 * OpenAI 兼容、MiniMax 那些都是「一个 HTTP POST，body 里塞 wav 或 base64」。
 * 火山走的是另一套：WebSocket 上跑自定义二进制帧，帧头写明消息类型、序号、
 * 序列化方式、压缩方式；音频帧是裸 PCM 分块；最后一帧要把序号写成负数当结束标记。
 * 文字回来也是同一种帧，载荷是 gzip 过的 JSON。
 *
 * 放在引擎层的理由和 [AsrProtocol] 一样：**帧头错一个字节，对方会直接断开**，
 * 这种地方必须能单测。
 *
 * ## 端点（Agent Plan 专属，不是标准豆包语音）
 *
 * - `wss://openspeech.bytedance.com/api/v3/plan/sauc/bigmodel_nostream`：一次发完、统一返回。
 * - `wss://openspeech.bytedance.com/api/v3/plan/sauc/bigmodel_async`：边发边出字。
 *
 * 输入法是「按住说话、松手出整句」，选 `nostream`：准确率优先，
 * 15 秒以内的短句子正好在这个端点的设计范围内。
 *
 * 注意标准豆包语音的 `/api/v3/sauc/bigmodel_nostream`（没有 `plan` 这一段）
 * 只认标准控制台的 API Key，Agent Plan 的专属 key 打过去会回 401。
 */
object VolcAsrProtocol {

    /** 设置页里的协议标识。 */
    const val PROTOCOL = "volc-ws"

    /** Agent Plan 的单流端点：发完音频，统一返回高精度结果。 */
    const val DEFAULT_ENDPOINT =
        "wss://openspeech.bytedance.com/api/v3/plan/sauc/bigmodel_nostream"

    /** Agent Plan 的双流端点：边发音频边返回累积文字，用于「边说边出字」。 */
    const val STREAMING_ENDPOINT =
        "wss://openspeech.bytedance.com/api/v3/plan/sauc/bigmodel_async"

    /**
     * 按「要不要边说边出字」换端点。
     *
     * 设置页里存的地址始终写 `bigmodel_nostream`（一次发完），打开流式开关时
     * 引擎把路径换成 `bigmodel_async`，用户不用自己改地址——改地址是这里
     * 最容易出错的一步。填了别的地址时原样返回，不瞎替换。
     */
    fun endpointFor(endpoint: String, streaming: Boolean): String = when {
        !streaming && endpoint.contains("bigmodel_async") ->
            endpoint.replace("bigmodel_async", "bigmodel_nostream")
        streaming && endpoint.contains("bigmodel_nostream") ->
            endpoint.replace("bigmodel_nostream", "bigmodel_async")
        else -> endpoint
    }

    /**
     * 资源 ID。
     *
     * 这不是模型名。`doubao-seed-asr-2.0` 是这个套餐里语音识别模型的名字，
     * 但接口要的是资源 ID，写错了对方会回 `resource not found` 之类的错误。
     * 小时版固定 `volc.seedasr.sauc.duration`。
     */
    const val RESOURCE_ID = "volc.seedasr.sauc.duration"

    /** 请求体里的模型名，固定 `bigmodel`。 */
    const val MODEL_NAME = "bigmodel"

    /** 音频格式：和 app 层的 AudioRecorder 一致，16 kHz 单声道 16 bit。 */
    const val SAMPLE_RATE = 16000
    const val CHANNEL = 1
    const val BITS = 16

    /** 每帧音频时长：200 ms = 16000 * 2 * 0.2。和官方示例一致。 */
    const val SEGMENT_BYTES = 6400

    /**
     * 流式模式每帧音频时长。
     *
     * 双流端点对实时性敏感：帧太大，出字会一跳一跳；帧太小，每帧都要
     * 走一次 gzip + 网络，反而更慢。100 ms 是实测下来两边的平衡点。
     */
    const val STREAM_SEGMENT_BYTES = 3200

    // 消息类型（帧头第 2 字节的高 4 位）
    const val MSG_FULL_CLIENT_REQUEST = 0b0001
    const val MSG_AUDIO_ONLY_REQUEST = 0b0010
    const val MSG_SERVER_FULL_RESPONSE = 0b1001
    const val MSG_SERVER_ERROR_RESPONSE = 0b1111

    // 标志位（帧头第 2 字节的低 4 位）
    const val FLAG_NO_SEQUENCE = 0b0000
    const val FLAG_POSITIVE_SEQUENCE = 0b0001
    const val FLAG_NEGATIVE_SEQUENCE = 0b0010
    const val FLAG_NEGATIVE_WITH_SEQUENCE = 0b0011

    /** 首包序号。后面的音频帧从 2 开始递增。 */
    const val FIRST_SEQUENCE = 1

    /** 一帧（已拆解）。 */
    data class Response(
        /** 消息类型，见 `MSG_*`。 */
        val type: Int,
        val flags: Int,
        /** 服务端回声的序号；没有序号就是 null。 */
        val sequence: Int?,
        /** 错误码；只有错误响应才有。 */
        val code: Int?,
        /** 解压后的 JSON 载荷；解析失败或为空就是 null。 */
        val json: MiniJson.JsonObject?,
        /** 原始载荷文本（排查用）。 */
        val raw: String?,
    ) {
        /** 是不是这一轮的最后一帧。 */
        val isFinal: Boolean get() = flags and FLAG_NEGATIVE_SEQUENCE != 0

        /** 是不是服务端报错。 */
        val isError: Boolean get() = type == MSG_SERVER_ERROR_RESPONSE
    }

    /**
     * 首包：告诉服务端音频格式和识别参数。
     *
     * @param language 例如 `zh-CN`；**留空**时模型会自动区分普通话和粤语、四川话等方言，
     *                 输入法场景留空反而更省事。
     */
    fun requestJson(language: String, uid: String = "shuangpin-ime"): String = buildString {
        append("{\"user\":{\"uid\":\"").append(escape(uid)).append("\"},")
        append("\"audio\":{")
        append("\"format\":\"pcm\",\"codec\":\"raw\",")
        append("\"rate\":").append(SAMPLE_RATE).append(',')
        append("\"bits\":").append(BITS).append(',')
        append("\"channel\":").append(CHANNEL)
        if (language.isNotBlank()) {
            append(",\"language\":\"").append(escape(language)).append('"')
        }
        append("},")
        append("\"request\":{")
        append("\"model_name\":\"").append(MODEL_NAME).append("\",")
        // ITN：数字、时间、金额按人话整理；标点：自动断句。
        append("\"enable_itn\":true,\"enable_punc\":true,\"enable_ddc\":true,")
        append("\"show_utterances\":true,\"enable_nonstream\":false")
        append("}}")
    }

    /**
     * 首包帧。
     *
     * @param sequence 从 [FIRST_SEQUENCE] 开始，后续音频帧逐帧 +1。
     */
    fun fullClientRequest(
        sequence: Int,
        json: String,
        useGzip: Boolean = true,
    ): ByteArray = frame(
        MSG_FULL_CLIENT_REQUEST,
        FLAG_POSITIVE_SEQUENCE,
        sequence,
        json.toByteArray(Charsets.UTF_8),
        useGzip,
    )

    /**
     * 音频帧。
     *
     * @param isLast 最后一帧：标志位换成 [FLAG_NEGATIVE_WITH_SEQUENCE]，
     *                序号取负。**这一步错了服务端会一直等，永远不出结果。**
     */
    fun audioChunk(
        sequence: Int,
        pcm: ByteArray,
        isLast: Boolean = false,
        useGzip: Boolean = true,
    ): ByteArray = frame(
        MSG_AUDIO_ONLY_REQUEST,
        if (isLast) FLAG_NEGATIVE_WITH_SEQUENCE else FLAG_POSITIVE_SEQUENCE,
        if (isLast) -sequence else sequence,
        pcm,
        useGzip,
    )

    /** 把整段 PCM 切成每帧 [SEGMENT_BYTES] 字节。 */
    fun segments(pcm: ByteArray, segmentBytes: Int = SEGMENT_BYTES): List<ByteArray> {
        if (pcm.isEmpty()) return emptyList()
        val size = segmentBytes.coerceAtLeast(2)
        val out = ArrayList<ByteArray>((pcm.size + size - 1) / size)
        var offset = 0
        while (offset < pcm.size) {
            val end = (offset + size).coerceAtMost(pcm.size)
            out.add(pcm.copyOfRange(offset, end))
            offset = end
        }
        return out
    }

    /**
     * 组装一帧。
     *
     * 帧结构（全部大端）：
     * ```
     * [0]      version(4bit)=1 | header size(4bit)=1（单位是 4 字节，所以头是 4 字节）
     * [1]      message type(4bit) | flags(4bit)
     * [2]      serialization(4bit)=1(JSON) | compression(4bit)=1(gzip)
     * [3]      保留位 0x00
     * [4..8)   序号 int32
     * [8..12)  载荷长度 uint32（gzip 之后的长度）
     * [12..)   gzip 载荷
     * ```
     */
    fun frame(
        messageType: Int,
        flags: Int,
        sequence: Int,
        payload: ByteArray,
        useGzip: Boolean = true,
    ): ByteArray {
        val body = if (useGzip) gzip(payload) else payload
        val out = ByteArrayOutputStream(12 + body.size)
        out.write(0x11)                                  // version 1 / header 1
        out.write((messageType shl 4) or (flags and 0x0F))
        out.write(if (useGzip) 0x11 else 0x10)           // JSON / gzip
        out.write(0x00)                                  // 保留位
        out.write(intBigEndian(sequence))
        out.write(intBigEndian(body.size))
        out.write(body)
        return out.toByteArray()
    }

    /**
     * 拆一帧服务端响应。
     *
     * @throws IllegalArgumentException 帧不完整
     */
    fun parse(frame: ByteArray): Response {
        require(frame.size >= 4) { "帧太短：${frame.size} 字节" }
        val headerSize = (frame[0].toInt() and 0x0F) * 4
        require(frame.size >= headerSize + 4) { "帧不完整" }
        val type = frame[1].toInt().ushr(4) and 0x0F
        val flags = frame[1].toInt() and 0x0F
        val serialization = frame[2].toInt().ushr(4) and 0x0F
        val compression = frame[2].toInt() and 0x0F

        var offset = headerSize
        var sequence: Int? = null
        if (flags and FLAG_POSITIVE_SEQUENCE != 0) {
            require(frame.size >= offset + 4) { "帧缺序号" }
            sequence = intFrom(frame, offset)
            offset += 4
        }

        var code: Int? = null
        if (type == MSG_SERVER_ERROR_RESPONSE) {
            require(frame.size >= offset + 4) { "错误帧缺错误码" }
            code = intFrom(frame, offset)
            offset += 4
        }

        require(frame.size >= offset + 4) { "帧缺载荷长度" }
        val size = intFrom(frame, offset).coerceAtLeast(0)
        offset += 4
        require(frame.size >= offset + size) {
            "载荷不完整：声明 $size 字节，实际 ${frame.size - offset} 字节"
        }

        val rawPayload = frame.copyOfRange(offset, offset + size)
        val body = if (compression == 1) gunzip(rawPayload) else rawPayload
        val raw = if (serialization == 1) String(body, Charsets.UTF_8) else null
        val json = if (raw != null) {
            try {
                MiniJson.parseObject(raw)
            } catch (t: Throwable) {
                null
            }
        } else {
            null
        }
        return Response(type, flags, sequence, code, json, raw)
    }

    /**
     * 从响应里取出识别的文字。
     *
     * 最终包的形状：
     * ```json
     * {"audio_info":{"duration":7296},"result":{"text":"…","utterances":[…]}}
     * ```
     * 兼容只有 `utterances`（没有 `text`）或顶层 `text` 的形态。
     */
    fun textFrom(response: Response): String? {
        val json = response.json ?: return null
        json.obj("result")?.string("text")?.takeIf { it.isNotBlank() }?.let { return it }
        json.obj("result")?.objList("utterances")
            ?.mapNotNull { it.string("text") }
            ?.joinToString("")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        json.string("text")?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    /**
     * 服务端报错的可读描述。
     *
     * 常见错误：
     * - `45000030` 套餐没开语音模型抵扣（控制台里开一下）
     * - `45000001` 请求参数不对
     * - `401` 之类是 key / 资源 ID 不对
     */
    fun errorFrom(response: Response): String {
        val detail = response.json?.string("error")
            ?: response.raw?.take(200)
            ?: ""
        return buildString {
            append("火山语音识别报错")
            response.code?.let { append("（$it）") }
            if (detail.isNotBlank()) append("：$detail")
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    fun gunzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(data)).use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun intBigEndian(value: Int): ByteArray = byteArrayOf(
        (value shr 24).toByte(),
        (value shr 16).toByte(),
        (value shr 8).toByte(),
        value.toByte(),
    )

    private fun intFrom(frame: ByteArray, offset: Int): Int =
        ((frame[offset].toInt() and 0xFF) shl 24) or
            ((frame[offset + 1].toInt() and 0xFF) shl 16) or
            ((frame[offset + 2].toInt() and 0xFF) shl 8) or
            (frame[offset + 3].toInt() and 0xFF)

    /** JSON 字符串转义。 */
    private fun escape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
    }
}
