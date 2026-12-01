package com.shuangpin.engine

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * 真实端点的联调测试（默认跳过）。
 *
 * 单测只能验证「组包/拆包和自己写得对得上」，验证不了「服务端认不认」。
 * 这个用例真的去连火山，把一段 16 kHz PCM 发过去，断言能拿到文字。
 *
 * 跑法（key 和音频只从环境变量读，别写进仓库）：
 * ```
 * VOLC_ASR_KEY=ark-xxx VOLC_ASR_AUDIO=D:/tmp/tts16k.pcm \
 *   ./gradlew.bat :engine:test --tests '*VolcAsrLiveTest'
 * ```
 * 音频要求：16 kHz 单声道 16 bit 的**裸 PCM**（不是 wav）。
 */
class VolcAsrLiveTest {

    @Test
    fun `真实端点能识别一段语音`() {
        val apiKey = System.getenv("VOLC_ASR_KEY")?.trim().orEmpty()
        val audioPath = System.getenv("VOLC_ASR_AUDIO")?.trim().orEmpty()
        assumeTrue("没设 VOLC_ASR_KEY / VOLC_ASR_AUDIO，跳过联调", apiKey.isNotBlank() && audioPath.isNotBlank())

        val pcm = File(audioPath).readBytes()
        assertTrue("音频太短，随便录一段也行", pcm.size > 32000)

        val (host, path) = VolcWsClient.splitUrl(VolcAsrProtocol.DEFAULT_ENDPOINT)!!
        val id = UUID.randomUUID().toString()
        val client = VolcWsClient(
            host,
            path,
            mapOf(
                "X-Api-Key" to apiKey,
                "X-Api-Resource-Id" to VolcAsrProtocol.RESOURCE_ID,
                "X-Api-Request-Id" to id,
                "X-Api-Connect-Id" to id,
                "X-Api-Sequence" to "-1",
            ),
        )
        try {
            client.connect()
            client.sendBinary(
                VolcAsrProtocol.fullClientRequest(1, VolcAsrProtocol.requestJson("zh-CN"))
            )

            var sequence = 2
            val chunks = VolcAsrProtocol.segments(pcm)
            for ((index, chunk) in chunks.withIndex()) {
                client.sendBinary(
                    VolcAsrProtocol.audioChunk(sequence, chunk, isLast = index == chunks.lastIndex)
                )
                sequence++
            }

            var text: String? = null
            while (true) {
                val response = VolcAsrProtocol.parse(client.readBinary())
                if (response.isError) {
                    throw AssertionError(VolcAsrProtocol.errorFrom(response))
                }
                if (response.isFinal) {
                    text = VolcAsrProtocol.textFrom(response)
                    break
                }
            }
            println("识别结果：$text")
            assertTrue("应认出「双拼」", text.orEmpty().contains("双拼"))
        } finally {
            client.close()
        }
    }
}
