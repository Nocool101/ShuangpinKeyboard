package com.shuangpin.ime.voice

import com.shuangpin.engine.AsrProtocol
import com.shuangpin.engine.VolcAsrProtocol
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 流式引擎的联调测试（默认跳过）。
 *
 * 单测验证不了「发送线程 + 读线程 + 有界队列」这套东西会不会死锁、
 * 结束帧发没发对。这里真的连火山：按录音线程的节奏喂 PCM（每 20 ms 一块），
 * 断言中间结果会一段段出来，最后整句也认对了。
 *
 * 跑法（key 和音频只从环境变量读）：
 * ```
 * VOLC_ASR_KEY=ark-xxx VOLC_ASR_AUDIO=D:/tmp/tts16k.pcm \
 *   ./gradlew.bat :app:testDebugUnitTest --tests '*VolcAsrEngineStreamingTest'
 * ```
 */
class VolcAsrEngineStreamingTest {

    @Test
    fun `流式引擎能边说边出字`() {
        val apiKey = System.getenv("VOLC_ASR_KEY")?.trim().orEmpty()
        val audioPath = System.getenv("VOLC_ASR_AUDIO")?.trim().orEmpty()
        assumeTrue(
            "没设 VOLC_ASR_KEY / VOLC_ASR_AUDIO，跳过联调",
            apiKey.isNotBlank() && audioPath.isNotBlank(),
        )

        val pcm = File(audioPath).readBytes()
        assumeTrue("音频太短", pcm.size > 32000)

        val partials = CopyOnWriteArrayList<String>()
        val latch = CountDownLatch(1)
        val result = arrayOfNulls<AsrResult>(1)

        val engine = VolcAsrEngine(
            config = AsrConfig(
                endpoint = VolcAsrProtocol.DEFAULT_ENDPOINT,
                model = "doubao-seed-asr-2.0",
                apiKey = apiKey,
                language = "zh-CN",
                protocol = AsrProtocol.PROTOCOL_VOLC_WS,
                resourceId = VolcAsrProtocol.RESOURCE_ID,
                streaming = true,
            ),
            onResult = { r ->
                result[0] = r
                latch.countDown()
            },
            onPartial = { text -> partials.add(text) },
        )

        // 模拟 AudioRecord：每 20 ms 喂 640 字节（16 kHz / 16 bit 单声道）
        var offset = 0
        while (offset < pcm.size) {
            val end = (offset + 640).coerceAtMost(pcm.size)
            engine.feed(pcm.copyOfRange(offset, end), end - offset)
            offset = end
            Thread.sleep(20)
        }
        engine.finish()

        assertTrue("30 秒内没拿到最终结果", latch.await(30, TimeUnit.SECONDS))
        println("中间结果 ${partials.size} 条：${partials.lastOrNull()}")
        println("最终结果：${result[0]}")
        assertTrue("中间结果至少要出来一次（不然就不是边说边出）", partials.size >= 2)
        assertTrue("最终结果应认出「双拼」", result[0]?.text.orEmpty().contains("双拼"))
    }
}
