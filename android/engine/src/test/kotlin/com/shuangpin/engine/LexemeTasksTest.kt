package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 新任务协议（随打随纠 / 超级联想 / 语音整理）的单测。
 *
 * 这里的四件事都必须成立，不然真机上就是「功能在跑，但结果进不来」：
 *
 * 1. **显式 task 要真的发出去**——服务端要按它选提示词，客户端要按它解析回复；
 * 2. **一个回复里的三路结果都要能解析**（next / corrections / answers），
 *    缺哪一路都不能把整个回复当失败；
 * 3. **提示词要按任务换**——同一段文字在纠错里是「待纠错」，
 *    在语音整理里是「转写原文」，用错提示词就会改错东西；
 * 4. **老协议不能坏**：没传 task 时仍按字段推断。
 */
class LexemeTasksTest {

    // ---------------------------------------------------------------
    // 提示词选择
    // ---------------------------------------------------------------

    @Test
    fun `整句随打随纠用专用提示词`() {
        val req = LexemeRequest(
            task = LexemeTask.SENTENCE,
            text = "最近早晚温差大，",
            pinyin = "zhuyibaonuan",
            input = "注意保南",
            candidates = listOf("注意保暖", "注意保南"),
        )
        val prompt = LexemePrompts.systemFor(req)
        assertTrue("整句提示词里要同时要求调序和纠错：$prompt", prompt.contains("随打随纠"))
        assertTrue("整句提示词要给出 corrections 这个字段：$prompt", prompt.contains("corrections"))
        assertTrue("整句模式下 input 应叫「当前整句」：${LexemePrompts.userFor(req)}",
            LexemePrompts.userFor(req).contains("当前整句"))
    }

    @Test
    fun `超级联想用答案提示词`() {
        val prompt = LexemePrompts.systemFor(
            LexemeRequest(task = LexemeTask.ANSWER, text = "大整数分解是什么意思")
        )
        assertTrue("缺少「超级联想」：$prompt", prompt.contains("超级联想"))
        assertTrue("缺少 answers 字段：$prompt", prompt.contains("answers"))
    }

    @Test
    fun `语音整理用整理提示词并标明原文`() {
        val req = LexemeRequest(task = LexemeTask.POLISH, input = "嗯那个我我想去")
        assertTrue("缺少「文字整理」：${LexemePrompts.systemFor(req)}",
            LexemePrompts.systemFor(req).contains("文字整理"))
        assertTrue("整理模式下 input 应叫「转写原文」：${LexemePrompts.userFor(req)}",
            LexemePrompts.userFor(req).contains("转写原文"))
    }

    @Test
    fun `没传 task 时仍按字段推断`() {
        assertEquals("有 input 走纠错", LexemePrompts.SYSTEM_CORRECT,
            LexemePrompts.systemFor(LexemeRequest(input = "我系广东人")))
        assertEquals("有候选池走消歧", LexemePrompts.SYSTEM_DISAMBIGUATE,
            LexemePrompts.systemFor(LexemeRequest(candidates = listOf("智慧", "指挥")))
        )
        assertEquals("只有拼音走补全", LexemePrompts.SYSTEM_COMPLETE,
            LexemePrompts.systemFor(LexemeRequest(pinyin = "zhihui")))
        assertEquals("都没有走下一词", LexemePrompts.SYSTEM_NEXT,
            LexemePrompts.systemFor(LexemeRequest(text = "今天天气")))
    }

    @Test
    fun `下一词提示词允许长句补全`() {
        assertTrue("下一词候选上限要放开到 16 字",
            LexemePrompts.SYSTEM_NEXT.contains("2~16 个汉字"))
    }

    // ---------------------------------------------------------------
    // 请求体 / 回复解析
    // ---------------------------------------------------------------

    @Test
    fun `显式 task 要发到服务端`() {
        val body = capture(
            LexemeRequest(
                task = LexemeTask.SENTENCE,
                text = "最近早晚温差大，",
                pinyin = "zhuyibaonuan",
                input = "注意保南",
                candidates = listOf("注意保暖"),
            ),
            """{"next":[]}""",
        )
        assertTrue("请求体缺 task：$body", body.contains("\"task\":\"sentence\""))
        assertTrue("请求体缺整句：$body", body.contains("\"input\":\"注意保南\""))
        assertTrue("请求体缺拼音：$body", body.contains("\"pinyin\":\"zhuyibaonuan\""))
    }

    @Test
    fun `一个回复里的三路结果都能解析`() {
        val reply = captureReply(
            LexemeRequest(task = LexemeTask.SENTENCE, input = "注意保南"),
            """{"next":["注意保暖"],"corrections":["注意保暖"],"answers":["多穿点"]}""",
        )
        assertNotNull("回复应该解析成功", reply)
        assertEquals(listOf("注意保暖"), reply!!.next)
        assertEquals(listOf("注意保暖"), reply.corrections)
        assertEquals(listOf("多穿点"), reply.answers)
    }

    @Test
    fun `火山端点要关掉 thinking`() {
        // 推理模型的 thinking 也吃 max_tokens：不关的话 1024 会被思考吃光，
        // 正文块为空 → 客户端收到空回复（实测「随打随纠怎么都不出来」的根因）。
        val body = capture(
            LexemeRequest(text = "测试"),
            """{"next":[]}""",
            path = "/volces.com",
            // 只有 Anthropic 协议这条路才会在客户端拼 thinking 开关
            protocol = LexemeClient.PROTOCOL_ANTHROPIC,
        )
        assertTrue("火山请求体缺 thinking 开关：$body",
            body.contains("\"thinking\":{\"type\":\"disabled\"}"))
    }

    @Test
    fun `别的端点不乱传 thinking 字段`() {
        // Claude / MiniMax 这类不一定认这个字段，乱传可能 400
        val body = capture(LexemeRequest(text = "测试"), """{"next":[]}""")
        assertFalse("非火山端点不该带 thinking：$body", body.contains("\"thinking\""))
    }

    @Test
    fun `缺 corrections 字段不让整个回复作废`() {
        val reply = captureReply(
            LexemeRequest(text = "今天天气"),
            """{"next":["真不错"]}""",
        )
        assertNotNull(reply)
        assertEquals(listOf("真不错"), reply!!.next)
        assertTrue(reply.corrections.isEmpty())
        assertTrue(reply.answers.isEmpty())
    }

    // ---------------------------------------------------------------
    // 辅助
    // ---------------------------------------------------------------

    /** 发一次请求，返回真正发出去的请求体。 */
    private fun capture(
        req: LexemeRequest,
        response: String,
        path: String = "",
        protocol: String = LexemeClient.PROTOCOL_SERVICE,
    ): String {
        var body = ""
        val done = java.util.concurrent.CountDownLatch(1)
        val server = fakeServer(response) { it -> body = it }
        LexemeClient("http://127.0.0.1:${server.localPort}$path", protocol = protocol) { }
            .request(req) { done.countDown() }
        done.await(10, java.util.concurrent.TimeUnit.SECONDS)
        server.close()
        return body
    }

    /** 发一次请求，返回解析出来的完整回复。 */
    private fun captureReply(req: LexemeRequest, response: String): LexemeReply? {
        var reply: LexemeReply? = null
        val done = java.util.concurrent.CountDownLatch(1)
        val server = fakeServer(response) { }
        LexemeClient("http://127.0.0.1:${server.localPort}") { }.requestReply(req) {
            reply = it
            done.countDown()
        }
        done.await(10, java.util.concurrent.TimeUnit.SECONDS)
        server.close()
        return reply
    }

    /** 起一个只回一次的假服务；[onBody] 拿到客户端真正发出去的 JSON。 */
    private fun fakeServer(response: String, onBody: (String) -> Unit): java.net.ServerSocket {
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            try {
                server.accept().use { s ->
                    val input = s.getInputStream()
                    val head = StringBuilder()
                    while (true) {
                        val b = input.read()
                        if (b < 0) break
                        head.append(b.toChar())
                        if (head.length >= 4 && head.substring(head.length - 4) == "\r\n\r\n") break
                    }
                    val len = Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE)
                        .find(head.toString())?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    val buf = ByteArray(len)
                    var read = 0
                    while (read < len) {
                        val n = input.read(buf, read, len - read)
                        if (n < 0) break
                        read += n
                    }
                    onBody(String(buf, 0, read, Charsets.UTF_8))

                    val resp = response.toByteArray(Charsets.UTF_8)
                    s.getOutputStream().apply {
                        write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: ${resp.size}\r\nConnection: close\r\n\r\n")
                                .toByteArray()
                        )
                        write(resp)
                        flush()
                    }
                }
            } catch (ignored: Throwable) {
                // 假服务，异常不用管
            }
        }
        worker.isDaemon = true
        worker.start()
        return server
    }
}
