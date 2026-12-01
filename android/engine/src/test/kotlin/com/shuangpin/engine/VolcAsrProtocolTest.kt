package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 火山方舟语音识别协议（二进制帧）的测试。
 *
 * 这些地方错了，用户看到的是「一直转圈」或「没听清」，而日志里什么都没有：
 * - 帧头第 2、3 字节写错 → 对方直接断连；
 * - 最后一帧序号没取负 → 服务端一直等音频发完；
 * - 响应里的文字藏在 `result.text` 而不是 `text`。
 */
class VolcAsrProtocolTest {

    // ---------------------------------------------------------------
    // 组包
    // ---------------------------------------------------------------

    @Test
    fun `首包帧头是固定的四个字节`() {
        val frame = VolcAsrProtocol.fullClientRequest(1, """{"a":1}""")
        assertEquals(0x11, frame[0].toInt() and 0xFF)   // version 1 / header 1
        assertEquals(0x11, frame[1].toInt() and 0xFF)   // 首包 / 带序号
        assertEquals(0x11, frame[2].toInt() and 0xFF)   // JSON / gzip
        assertEquals(0x00, frame[3].toInt() and 0xFF)
    }

    @Test
    fun `序号和载荷长度都是大端`() {
        val frame = VolcAsrProtocol.fullClientRequest(1, """{"a":1}""")
        assertEquals(1, beInt(frame, 4))
        // 载荷长度 = gzip 之后的真实长度，不能写原文长度
        assertEquals(frame.size - 12, beInt(frame, 8))
        assertEquals("""{"a":1}""", String(VolcAsrProtocol.gunzip(frame.copyOfRange(12, frame.size))))
    }

    @Test
    fun `音频帧用音频消息类型`() {
        val frame = VolcAsrProtocol.audioChunk(2, ByteArray(6400))
        assertEquals(0x21, frame[1].toInt() and 0xFF)   // 音频包 / 带正序号
    }

    @Test
    fun `最后一帧标志位是 3 且序号取负`() {
        val frame = VolcAsrProtocol.audioChunk(37, ByteArray(3098), isLast = true)
        assertEquals(0x23, frame[1].toInt() and 0xFF)
        // 帧头里的序号取负：服务端靠这个知道音频发完了
        assertEquals(-37, beInt(frame, 4))
    }

    @Test
    fun `不压缩时压缩位是 0`() {
        val frame = VolcAsrProtocol.audioChunk(2, ByteArray(6400), useGzip = false)
        assertEquals(0x10, frame[2].toInt() and 0xFF)
        assertEquals(6400, beInt(frame, 8))
    }

    @Test
    fun `音频按 200 毫秒切块`() {
        // 7.2968 秒 ≈ 233498 字节 → 37 块，最后一块 3098 字节
        val segments = VolcAsrProtocol.segments(ByteArray(233498))
        assertEquals(37, segments.size)
        assertEquals(6400, segments.first().size)
        assertEquals(3098, segments.last().size)
        assertEquals(233498, segments.sumOf { it.size })
    }

    @Test
    fun `空音频切成空列表`() {
        assertTrue(VolcAsrProtocol.segments(ByteArray(0)).isEmpty())
    }

    // ---------------------------------------------------------------
    // 请求体
    // ---------------------------------------------------------------

    @Test
    fun `请求体里音频参数与录音器一致`() {
        val json = VolcAsrProtocol.requestJson("")
        assertTrue(json.contains(""""format":"pcm""""))
        assertTrue(json.contains(""""rate":16000"""))
        assertTrue(json.contains(""""bits":16"""))
        assertTrue(json.contains(""""channel":1"""))
        assertTrue(json.contains(""""model_name":"bigmodel""""))
        assertTrue(json.contains(""""enable_punc":true"""))
    }

    @Test
    fun `语言留空时不写进请求体`() {
        val json = VolcAsrProtocol.requestJson("")
        assertFalse("留空让服务端自动识别方言", json.contains(""""language""""))
    }

    @Test
    fun `指定语言时写进音频参数`() {
        val json = VolcAsrProtocol.requestJson("zh-CN")
        assertTrue(json.contains(""""language":"zh-CN""""))
    }

    // ---------------------------------------------------------------
    // 解包
    // ---------------------------------------------------------------

    @Test
    fun `最终包能取到整句文字`() {
        val frame = serverFrame(
            type = VolcAsrProtocol.MSG_SERVER_FULL_RESPONSE,
            flags = VolcAsrProtocol.FLAG_NEGATIVE_WITH_SEQUENCE,
            sequence = 9,
            json = REAL_FINAL_JSON,
        )
        val response = VolcAsrProtocol.parse(frame)
        assertTrue("最后一帧是结束标记", response.isFinal)
        assertEquals(9, response.sequence)
        assertFalse(response.isError)
        assertEquals(
            "你好，这是双拼输入法的语音识别测试，请把这句话转成文字。",
            VolcAsrProtocol.textFrom(response),
        )
    }

    @Test
    fun `中间包还没有文字`() {
        val frame = serverFrame(
            type = VolcAsrProtocol.MSG_SERVER_FULL_RESPONSE,
            flags = VolcAsrProtocol.FLAG_POSITIVE_SEQUENCE,
            sequence = 1,
            json = """{"audio_info":{"duration":0},"result":{"text":""}}""",
        )
        val response = VolcAsrProtocol.parse(frame)
        assertFalse(response.isFinal)
        assertNull(VolcAsrProtocol.textFrom(response))
    }

    @Test
    fun `没有 text 时从 utterances 拼`() {
        val frame = serverFrame(
            type = VolcAsrProtocol.MSG_SERVER_FULL_RESPONSE,
            flags = VolcAsrProtocol.FLAG_NEGATIVE_WITH_SEQUENCE,
            sequence = 2,
            json = """{"result":{"utterances":[{"text":"你好"},{"text":"世界"}]}}""",
        )
        assertEquals("你好世界", VolcAsrProtocol.textFrom(VolcAsrProtocol.parse(frame)))
    }

    @Test
    fun `错误包能解出错误码和原因`() {
        // 实测：套餐没开语音抵扣时服务端返回的就是这一帧
        val frame = serverFrame(
            type = VolcAsrProtocol.MSG_SERVER_ERROR_RESPONSE,
            flags = VolcAsrProtocol.FLAG_NO_SEQUENCE,
            sequence = null,
            code = 45000030,
            json = """{"error":"acquire failed err: Agent Plan deduction is not enabled for this account or seat."}""",
        )
        val response = VolcAsrProtocol.parse(frame)
        assertTrue(response.isError)
        assertEquals(45000030, response.code)
        val message = VolcAsrProtocol.errorFrom(response)
        assertTrue(message.contains("45000030"))
        assertTrue("错误原因要带上，用户才知道去开抵扣", message.contains("deduction"))
        assertNotNull(response.raw)
    }

    @Test
    fun `帧太短会抛异常而不是返回错数据`() {
        try {
            VolcAsrProtocol.parse(byteArrayOf(0x11, 0x11))
            throw AssertionError("应当抛异常")
        } catch (expected: IllegalArgumentException) {
            // 正常
        }
    }

    // ---------------------------------------------------------------
    // 地址
    // ---------------------------------------------------------------

    @Test
    fun `wss 地址能拆成 host 和 path`() {
        val (host, path) = VolcWsClient.splitUrl(VolcAsrProtocol.DEFAULT_ENDPOINT)!!
        assertEquals("openspeech.bytedance.com", host)
        assertEquals("/api/v3/plan/sauc/bigmodel_nostream", path)
    }

    @Test
    fun `流式开关会换端点`() {
        assertEquals(
            VolcAsrProtocol.STREAMING_ENDPOINT,
            VolcAsrProtocol.endpointFor(VolcAsrProtocol.DEFAULT_ENDPOINT, streaming = true),
        )
        assertEquals(
            VolcAsrProtocol.DEFAULT_ENDPOINT,
            VolcAsrProtocol.endpointFor(VolcAsrProtocol.STREAMING_ENDPOINT, streaming = false),
        )
        // 用户填了别家的地址：原样返回，不能瞎替换
        val other = "https://api.openai.com/v1/audio/transcriptions"
        assertEquals(other, VolcAsrProtocol.endpointFor(other, streaming = true))
        assertEquals(other, VolcAsrProtocol.endpointFor(other, streaming = false))
    }

    @Test
    fun `不是 wss 的地址不会被硬拆`() {
        assertNull(VolcWsClient.splitUrl("https://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream"))
        assertNull(VolcWsClient.splitUrl(""))
    }

    // ---------------------------------------------------------------
    // 工具
    // ---------------------------------------------------------------

    /** 构造一帧服务端响应（客户端不会发这种帧，所以不能复用 `frame()`）。 */
    private fun serverFrame(
        type: Int,
        flags: Int,
        sequence: Int?,
        json: String,
        code: Int? = null,
    ): ByteArray {
        val body = VolcAsrProtocol.gzip(json.toByteArray(Charsets.UTF_8))
        val out = ByteArrayOutputStream()
        out.write(0x11)
        out.write((type shl 4) or flags)
        out.write(0x11)
        out.write(0x00)
        if (flags and VolcAsrProtocol.FLAG_POSITIVE_SEQUENCE != 0) {
            out.write(int32(sequence ?: 0))
        }
        if (type == VolcAsrProtocol.MSG_SERVER_ERROR_RESPONSE) {
            out.write(int32(code ?: 0))
        }
        out.write(int32(body.size))
        out.write(body)
        return out.toByteArray()
    }

    private fun int32(value: Int): ByteArray = byteArrayOf(
        (value shr 24).toByte(),
        (value shr 16).toByte(),
        (value shr 8).toByte(),
        value.toByte(),
    )

    private fun beInt(frame: ByteArray, offset: Int): Int =
        ((frame[offset].toInt() and 0xFF) shl 24) or
            ((frame[offset + 1].toInt() and 0xFF) shl 16) or
            ((frame[offset + 2].toInt() and 0xFF) shl 8) or
            (frame[offset + 3].toInt() and 0xFF)

    companion object {
        /** 真实返回（截掉了 words 数组，其余原样）。 */
        private const val REAL_FINAL_JSON =
            """{"audio_info":{"duration":7296},"result":{"additions":{"log_id":"2026120115283971757EF073AC89A6E86E"},"text":"你好，这是双拼输入法的语音识别测试，请把这句话转成文字。","utterances":[{"additions":{"fixed_prefix_result":"","source":"stream","speaker_id":"0"},"definite":true,"end_time":6520,"start_time":120,"text":"你好，这是双拼输入法的语音识别测试，请把这句话转成文字。"}]}}"""
    }
}
