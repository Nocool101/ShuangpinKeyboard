package com.shuangpin.engine

import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * 云端联想的请求参数。
 *
 * 三个字段对应三种「问法」，服务端按「有没有候选池」决定怎么用：
 *
 * | 字段 | 含义 |
 * |---|---|
 * | [text] | 已上屏的中文上文——「用户刚才打了什么」 |
 * | [pinyin] | 用户当前正在输入的拼音——「用户正在打什么」 |
 * | [candidates] | 引擎这一轮给出的候选池——「机器觉得可能是这些」 |
 *
 * - 给了候选池 → **消歧模式**：让云端按上文给候选池重新排序。
 *   本地分词分不出「智慧」还是「指挥」，但有了上文就能判断。
 * - 只给拼音 → **补全模式**：这个拼音最可能是什么词。
 * - 两个都不给 → **下一词模式**：接下来该打什么词。
 *
 * 另外三个字段是「可配置大模型」带来的：
 *
 * | 字段 | 含义 |
 * |---|---|
 * | [input] | 刚上屏、拿来纠错的文本（**纠错模式**） |
 * | [model] | 模型名。不填就用服务端自己配的那个 |
 * | [apiKey] | 直连厂商时用的 key（走自建服务时不用填） |
 */
data class LexemeRequest(
    /** 已上屏的中文上文。 */
    val text: String = "",
    /** 用户当前正在输入的拼音。 */
    val pinyin: String = "",
    /** 引擎这一轮的候选池（消歧模式用；空 = 不是消歧模式）。 */
    val candidates: List<String> = emptyList(),
    /** 刚上屏、待纠错的文本（纠错模式用）。 */
    val input: String = "",
    /** 模型名；空 = 用服务端默认的。 */
    val model: String = "",
    /** 直连厂商时用的 key；空 = 走自建服务（key 在服务端）。 */
    val apiKey: String = "",
    /** 采样温度。 */
    val temperature: Float = 0.3f,
    /**
     * 显式任务类型（[LexemeTask]）。
     *
     * 空 = 按老规则从字段推断（input → 纠错、candidates → 消歧、
     * pinyin → 补全、都没有 → 下一词）。
     *
     * 新能力（整句随打随纠 / 超级联想 / 语音整理）必须显式指定：
     * 这些任务的字段组合跟老的四种模式**撞车**（比如整句纠错同时带
     * 上文、拼音、候选池、整句），只靠「哪个字段非空」分不开。
     */
    val task: String = "",
) {
    /** 什么也没问——不发请求。 */
    val isEmpty: Boolean
        get() = text.isBlank() && pinyin.isBlank() && candidates.isEmpty() && input.isBlank()
}

/**
 * 云端回复的完整内容。
 *
 * 以前只有 [next] 一个字段（下一词 / 消歧 / 纠错都挤在里面），
 * 现在多了两路：
 *
 * | 字段 | 谁给的 | 含义 |
 * |---|---|---|
 * | [next] | 下一词 / 消歧 / 补全 / 纠错 / 整理 | 主要还是「候选」——语义由请求的 task 决定 |
 * | [corrections] | 整句随打随纠 | 当前这串拼音拼出来的整句里，哪些字选错了 |
 * | [answers] | 超级联想 | 针对一个疑问句的简短答案 / 解释 |
 *
 * **一个回复里可以同时有两种结果**：整句随打随纠一次请求
 * 既要把候选池按上文重排（[next]），又要给当前整句的修正项
 * （[corrections]）——分成两次请求会多花一倍延迟和 token。
 */
data class LexemeReply(
    val next: List<String> = emptyList(),
    val corrections: List<String> = emptyList(),
    val answers: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = next.isEmpty() && corrections.isEmpty() && answers.isEmpty()
}

/**
 * 显式任务类型。
 *
 * 服务端（`tools/lexeme_server.mjs`）和客户端用的是同一套名字，
 * 改一边就要改另一边——不然直连厂商时提示词对、自建服务时对不上。
 */
object LexemeTask {
    /** 下一词：只给上文，预测接下来打什么（默认，空串）。 */
    const val NEXT = ""

    /** 消歧：给了候选池，按上文重排。 */
    const val DISAMBIGUATE = "disambiguate"

    /** 纠错：改刚上屏的错别字。 */
    const val CORRECT = "correct"

    /** 补全：给了拼音，猜这个词。 */
    const val COMPLETE = "complete"

    /** 整句随打随纠：候选调序 + 当前整句的修正项，一次请求两件事。 */
    const val SENTENCE = "sentence"

    /** 超级联想：疑问句 → 简短答案。 */
    const val ANSWER = "answer"

    /** 语音整理：转写文本 → 去掉口水词 / 重复 / 改口，补标点。 */
    const val POLISH = "polish"
}

/**
 * 云端「下一词预测」客户端。
 *
 * 只跟**自建服务**说话，不直接调模型 API：
 * API key 留在服务端，输入法里只有一个端点地址。
 *
 * 协议（`tools/lexeme_server.mjs`）：
 * ```
 * POST {endpoint}/lexeme
 *   {"text":"智慧","pinyin":"zhihui","candidates":["智慧","指挥"],"schema":2}
 * →  200
 *   {"next":["智慧"]}
 * ```
 *
 * 也支持**直连厂商**：
 *
 * - OpenAI 兼容（`/chat/completions`）：
 * ```
 * POST {endpoint}/chat/completions
 *   {"model":"xxx","messages":[{"role":"user","content":"..."}]}
 * →  200
 *   {"choices":[{"message":{"content":"{\"next\":[\"智慧\"]}"}}]}
 * ```
 *
 * - Anthropic 兼容（`/v1/messages`）：
 * ```
 * POST {endpoint}/v1/messages
 *   Headers: x-api-key: <key>, anthropic-version: 2023-06-01
 *   {"model":"xxx","max_tokens":512,"system":"...","messages":[...]}
 * →  200
 *   {"content":[{"type":"text","text":"{\"next\":[\"智慧\"]}"}]}
 * ```
 *   MiniMax / Claude 这类地址（`…/anthropic`）都是这一套：
 *   **拿 OpenAI 的路径去打会 404**，所以地址里带 `/anthropic` 时自动走这条。
 *
 * **失败一律当没有**：网络不通、服务端 500、返回看不懂——都只是没有联想建议，
 * 输入法该怎样还怎样（联想是加分项，不是依赖项）。
 */
class LexemeClient(
    private val endpoint: String,
    /**
     * 协议模式：
     * - [PROTOCOL_SERVICE]：自建服务（默认），走 `/lexeme`
     * - [PROTOCOL_OPENAI]：直连厂商（OpenAI 兼容），走 `/chat/completions`
     */
    private val protocol: String = PROTOCOL_AUTO,
    /** 出错时把原因报出去（logcat 在有些 ROM 上被过滤，得落到文件里）。 */
    private val onError: (String) -> Unit = {},
) {

    private val executor = Executors.newSingleThreadExecutor(
        ThreadFactory { r -> Thread(r, "shuangpin-lexeme").apply { isDaemon = true } },
    )

    private val lock = Any()

    /** 工作线程是否已经起来了（起来之后就不该再起第二个）。 */
    private var running = false

    /**
     * 正在发的那个请求。
     *
     * **它绝不能被后来的请求顶掉**——已经在飞的东西就是发出去了，
     * 顶掉等于让服务端白收一次请求、客户端白等一次结果。
     *
     * （`internal` 是为了让单测能直接摆出「在飞 + 排队」的状态，
     * 见 `LexemeClientTest`。）
     */
    internal var inFlight: Pair<LexemeRequest, (LexemeReply?) -> Unit>? = null

    /**
     * 排队中的请求。
     *
     * **只留最新的一次**：旧的已经被用户的新输入取代了，问它纯属浪费。
     *
     * 为什么要有排队而不是「在飞就丢掉」：
     * 上屏后发的「下一词」请求还在飞，用户紧接着敲下一个字——
     * 这时发的「消歧」请求如果直接丢掉，功能就等于没有。
     */
    internal var queued: Pair<LexemeRequest, (LexemeReply?) -> Unit>? = null

    /**
     * 请求联想建议（旧接口：只要 `next`）。
     *
     * @param req      请求参数（上下文 / 拼音 / 候选池 / 模型 / key）
     * @param callback 成功时给建议列表，失败时给 null
     */
    fun request(req: LexemeRequest, callback: (List<String>?) -> Unit) {
        requestReply(req) { reply -> callback(reply?.next) }
    }

    /**
     * 请求完整的云端回复（next + corrections + answers）。
     *
     * 两条路共用同一个单线程队列：**同一时刻只有一个模型请求在飞**，
     * 后来的排队、排队槽只留最新的一条（见 [takeJob] 的注释）。
     *
     * @param callback 成功时给完整回复；失败 / 被顶掉时给 null
     */
    fun requestReply(req: LexemeRequest, callback: (LexemeReply?) -> Unit) {
        if (endpoint.isBlank() || req.isEmpty) {
            callback(null)
            return
        }
        var dropped: ((LexemeReply?) -> Unit)? = null
        val needWorker = synchronized(lock) {
            if (inFlight != null) {
                // 已经有一个在飞：新的排队，排队的那个旧的作废
                dropped = queued?.second
                queued = req to callback
                false
            } else {
                inFlight = req to callback
                running = true
                true
            }
        }
        // 被顶掉的那次，回调也要走一遍——不能留个悬着的回调。
        dropped?.invoke(null)
        if (needWorker) executor.execute { loop() }
    }

    /**
     * 依次把请求跑完。
     *
     * 写成循环而不是递归——递归的话请求一多就爆栈。
     */
    private fun loop() {
        while (true) {
            val (req, callback) = takeJob() ?: return

            var result: LexemeReply? = null
            var failure: Throwable? = null
            try {
                result = doRequest(req)
            } catch (t: Throwable) {
                failure = t
                result = null
            }
            failure?.let {
                // 引擎模块是纯 JVM，不能用 android.util.Log；
                // 错误通过 onError 回调交给上层（它会落到文件里）
                onError("${it.javaClass.simpleName}: ${it.message}")
            }
            callback(result)
        }
    }

    /**
     * 取下一个要处理的活儿。
     *
     * **取走在飞的不许动排队的。**
     *
     * 踩过这个坑：提交一次上屏会**连着**发两个请求——先「下一词」，再「纠错」。
     * 这两次调用之间只隔几微秒，而工作线程这时候往往**还没被调度起来**
     * （手机上主线程正忙着，新建的工作线程要等调度器空出来）。
     * 于是第二个请求进了「排队槽」；接着工作线程起来取活儿，
     * 如果顺手把排队槽也清掉，第二个请求就这么**静默丢了**。
     *
     * 表现是「纠错时灵时不灵」——下一词那次请求慢的时候更容易复现。
     */
    internal fun takeJob(): Pair<LexemeRequest, (LexemeReply?) -> Unit>? = synchronized(lock) {
        val flying = inFlight
        if (flying != null) {
            inFlight = null
            return@synchronized flying
        }
        val q = queued
        queued = null
        if (q == null) running = false
        q
    }

    /** 自动识别出来的协议（识别一次后缓存；地址换了就重建 client）。 */
    @Volatile
    private var detected: String? = null

    private fun doRequest(req: LexemeRequest): LexemeReply? =
        when (protocol) {
            PROTOCOL_ANTHROPIC -> doAnthropic(req)
            // 老兼容：选了 OpenAI 兼容、但地址里带 /anthropic —— 这种必须走
            // Anthropic 协议（OpenAI 的 /chat/completions 打过去会 404）。
            PROTOCOL_OPENAI -> if (usesAnthropic()) doAnthropic(req) else doOpenAi(req)
            PROTOCOL_SERVICE -> doService(req)
            else -> doAuto(req)
        }

    /**
     * **自动识别协议**：用户只填地址，不用选协议形状。
     *
     * 先按地址特征判断（不花钱、0 延迟），识别错了再换另一种协议**重试一次**。
     * 地址特征：
     * - `/anthropic` `/api/plan` `/v1/messages` → Anthropic 兼容
     * - `http://` / `:8787` / `/lexeme` → 自建联想服务
     * - 其余 → OpenAI 兼容
     *
     * 回退只回退一次：确认错误的请求已经发过一次，再发另一种最多多花一次。
     */
    private fun doAuto(req: LexemeRequest): LexemeReply? {
        val p = detected ?: detectProtocol()
        detected = p
        requestWith(p, req)?.let { return it }
        // 第一次失败 → 换一种（openai ↔ anthropic）；自建服务不参与猜。
        val alt = when (p) {
            PROTOCOL_OPENAI -> PROTOCOL_ANTHROPIC
            PROTOCOL_ANTHROPIC -> PROTOCOL_OPENAI
            else -> PROTOCOL_OPENAI
        }
        val r = requestWith(alt, req)
        if (r != null) detected = alt
        return r
    }

    private fun requestWith(p: String, req: LexemeRequest): LexemeReply? = when (p) {
        PROTOCOL_ANTHROPIC -> doAnthropic(req)
        PROTOCOL_OPENAI -> doOpenAi(req)
        PROTOCOL_SERVICE -> doService(req)
        else -> null
    }

    /** 按地址特征猜协议。 */
    private fun detectProtocol(): String {
        val e = endpoint.lowercase()
        return when {
            e.contains("/anthropic") || e.contains("/api/plan") ||
                e.contains("/v1/messages") -> PROTOCOL_ANTHROPIC
            e.contains("/lexeme") || e.contains(":8787") || e.startsWith("http://") ->
                PROTOCOL_SERVICE
            else -> PROTOCOL_OPENAI
        }
    }

    /**
     * 这次请求是不是走 **Anthropic 兼容**协议。
     *
     * 两种情况都算：
     * - 协议明确选了「Anthropic 兼容」
     * - 协议是「直连厂商」，但地址里带着 `/anthropic`
     *   （MiniMax、Claude 这类的地址长这样）。
     *   **这种必须走 Anthropic 协议**：OpenAI 那条路是 `…/chat/completions`，
     *   拿它去打 `/anthropic` 会 404——用户填了地址却连不上，多半就栽在这里。
     */
    private fun usesAnthropic(): Boolean =
        protocol == PROTOCOL_ANTHROPIC || endpoint.contains("/anthropic", ignoreCase = true)

    /**
     * 直连 Anthropic 兼容厂商：`POST {endpoint}/v1/messages`。
     *
     * 跟 OpenAI 那套三处不同：
     * - 头：`x-api-key` + `anthropic-version`（不是 `Authorization: Bearer`）
     * - 体：`system` 是单独的字段，不是 messages 里的一条
     * - 响应：正文在 `content[].text`（可能还夹着 thinking 块，要跳过）
     */
    private fun doAnthropic(req: LexemeRequest): LexemeReply? {
        val url = endpoint.trimEnd('/').let {
            if (it.endsWith("/v1/messages")) it else "$it/v1/messages"
        }
        val conn = open(url)
        applyApiKey(conn, req.apiKey, anthropic = true)
        try {
            writeBody(conn, buildAnthropicBody(req))
            val code = conn.responseCode
            if (code != 200) {
                onError("HTTP $code")
                return null
            }
            val resp = readBody(conn)
            val obj = MiniJson.parseObject(resp)
            // content 是一串块：thinking 块没有 text，只有 text 块有
            val text = obj.objList("content")
                .mapNotNull { it.string("text") }
                .joinToString("\n")
            if (text.isBlank()) return null
            return parseReplyFromText(text)
        } finally {
            conn.disconnect()
        }
    }

    /** 自建服务：`POST {endpoint}/lexeme`。 */
    private fun doService(req: LexemeRequest): LexemeReply? {
        val conn = open(endpoint.trimEnd('/') + "/lexeme")
        try {
            val body = buildServiceBody(req)
            writeBody(conn, body)
            val code = conn.responseCode
            if (code != 200) {
                onError("HTTP $code")
                return null
            }
            val resp = readBody(conn)
            return parseReplyFromJson(MiniJson.parseObject(resp))
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 直连厂商（OpenAI 兼容）：`POST {endpoint}/chat/completions`。
     *
     * 模型的回复是一段文本，里面嵌着 `{"next":[...]}`——
     * 要先把它抠出来再解析（模型偶尔会带解释或代码块）。
     */
    private fun doOpenAi(req: LexemeRequest): LexemeReply? {
        val url = endpoint.trimEnd('/').let {
            if (it.endsWith("/chat/completions")) it else "$it/chat/completions"
        }
        val conn = open(url)
        applyApiKey(conn, req.apiKey, anthropic = false)
        try {
            val body = buildOpenAiBody(req)
            writeBody(conn, body)
            val code = conn.responseCode
            if (code != 200) {
                onError("HTTP $code")
                return null
            }
            val resp = readBody(conn)
            val obj = MiniJson.parseObject(resp)
            val content = obj.objList("choices").firstOrNull()
                ?.obj("message")?.string("content") ?: return null
            return parseReplyFromText(content)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 把 API key 放进请求头。
     *
     * ⚠ 以前**根本没发**，直连厂商这条路等于永远 401——
     * 现在协议对、地址对的话就能真的连上。
     */
    private fun applyApiKey(conn: HttpURLConnection, key: String, anthropic: Boolean) {
        if (key.isBlank()) return
        if (anthropic) {
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
        } else {
            conn.setRequestProperty("Authorization", "Bearer $key")
        }
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        return conn
    }

    private fun writeBody(conn: HttpURLConnection, body: String) {
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
    }

    private fun readBody(conn: HttpURLConnection): String =
        conn.inputStream.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText)

    /** 拼请求体。JSON 手拼，避免引擎模块引入依赖。 */
    private fun buildServiceBody(req: LexemeRequest): String {
        val sb = StringBuilder()
        sb.append("{\"text\":").append(jsonString(req.text))
        sb.append(",\"pinyin\":").append(jsonString(req.pinyin))
        sb.append(",\"input\":").append(jsonString(req.input))
        sb.append(",\"candidates\":[")
        req.candidates.forEachIndexed { i, c ->
            if (i > 0) sb.append(',')
            sb.append(jsonString(c))
        }
        sb.append("]")
        if (req.model.isNotBlank()) sb.append(",\"model\":").append(jsonString(req.model))
        if (req.task.isNotBlank()) sb.append(",\"task\":").append(jsonString(req.task))
        sb.append(",\"temperature\":").append(req.temperature)
        sb.append(",\"schema\":2}")
        return sb.toString()
    }

    /** 拼 OpenAI 兼容的请求体。 */
    private fun buildOpenAiBody(req: LexemeRequest): String {
        val sb = StringBuilder()
        sb.append("{\"model\":").append(jsonString(req.model))
        sb.append(",\"temperature\":").append(req.temperature)
        sb.append(",\"max_tokens\":1024")
        sb.append(",\"messages\":[")
        sb.append("{\"role\":\"system\",\"content\":").append(jsonString(LexemePrompts.systemFor(req)))
        sb.append("},{\"role\":\"user\",\"content\":").append(jsonString(LexemePrompts.userFor(req)))
        sb.append("}]}")
        return sb.toString()
    }

    /**
     * 拼 Anthropic 兼容的请求体。
     *
     * 和 OpenAI 那版的差别：`system` 是顶层字段，不塞进 messages。
     */
    private fun buildAnthropicBody(req: LexemeRequest): String {
        val sb = StringBuilder()
        sb.append("{\"model\":").append(jsonString(req.model))
        sb.append(",\"max_tokens\":1024")
        sb.append(",\"temperature\":").append(req.temperature)
        // **火山的推理模型必须关掉 thinking**。
        //
        // 踩过的坑：它的回答先写一大段 thinking，而 thinking 也算
        // max_tokens。1 万 token 的思考把 1024 全吃光，正文块直接为空——
        // 客户端解析成空回复，表现就是「随打随纠/答案怎么都不出来」。
        // 实测同一个请求：不关 16.9 s 且空正文；关掉 1.1 s / `output_tokens=21`
        // 且 JSON 完全正确。
        //
        // 只对火山加：别的 Anthropic 兼容厂商（Claude / MiniMax）不一定会认这个字段，
        // 乱传可能导致 400。
        if (suppressThinking()) {
            sb.append(",\"thinking\":{\"type\":\"disabled\"}")
        }
        sb.append(",\"system\":").append(jsonString(LexemePrompts.systemFor(req)))
        sb.append(",\"messages\":[{\"role\":\"user\",\"content\":")
            .append(jsonString(LexemePrompts.userFor(req)))
            .append("}]}")
        return sb.toString()
    }

    /**
     * 这个端点是不是火山方舟（需要关 thinking）。
     *
     * 不按「协议」判断：OpenAI 兼容那条路也可能连火山。
     */
    private fun suppressThinking(): Boolean =
        endpoint.contains("volces.com") || endpoint.contains("/api/plan")

    /** 从模型的文字回复里抠出 JSON 对象，再拆成完整回复。 */
    private fun parseReplyFromText(text: String): LexemeReply? {
        var s = text.trim()
        val fence = Regex("```(?:json)?\\s*([\\s\\S]*?)```").find(s)
        if (fence != null) s = fence.groupValues[1].trim()
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            parseReplyFromJson(MiniJson.parseObject(s.substring(start, end + 1)))
        } catch (t: Throwable) {
            null
        }
    }

    /** 把服务端 / 模型给的 JSON 对象折成 [LexemeReply]。 */
    private fun parseReplyFromJson(obj: MiniJson.JsonObject): LexemeReply = LexemeReply(
        next = obj.strings("next").filter { it.isNotBlank() },
        corrections = obj.strings("corrections").filter { it.isNotBlank() },
        answers = obj.strings("answers").filter { it.isNotBlank() },
    )

    /** 极简 JSON 字符串转义。 */
    private fun jsonString(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
        }
        return "\"$sb\""
    }

    companion object {
        /** 自动识别协议（默认）：按地址猜，猜错自动换一种重试。 */
        const val PROTOCOL_AUTO = "auto"

        /** 自建服务协议。 */
        const val PROTOCOL_SERVICE = "service"

        /** 直连厂商（OpenAI 兼容）协议。 */
        const val PROTOCOL_OPENAI = "openai"

        /** 直连厂商（Anthropic 兼容）协议。 */
        const val PROTOCOL_ANTHROPIC = "anthropic"

        private const val CONNECT_TIMEOUT_MS = 2000

        /**
         * 读超时给得宽：模型本身要 1~2.5 秒出结果，慢的时候能到 5 秒，
         * **推理型模型（MiniMax M2.5）偶尔要 12 秒以上**。
         *
         * 实测踩过：模型跑了 12.4 秒才回，客户端 10 秒就断了，
         * 结果服务端明明返回了正确内容，客户端却当成失败——
         * 「下一词」时灵时不灵的另一半原因。
         *
         * 这是在后台线程跑的，超时再宽也不影响打字——
         * 超时只是「这次没等到」，不是「输入不能用」。
         */
        private const val READ_TIMEOUT_MS = 20_000
    }
}

/**
 * 下一词建议的清洗。
 *
 * 云端模型收到上文「火焰」，很爱回「火焰山」——它把**整句**都给了出来。
 * 但候选栏里的这个词是**接着上文往上加**的：
 * 显示「火焰山」，用户点一下得到的是「火焰火焰山」，上文重复了一遍。
 *
 * 所以这里把「上文的后缀 ∩ 词的前缀」削掉：
 * 「火焰山」→「山」，用户点一下才是「火焰山」。
 */
object NextWords {

    /**
     * 削掉一个建议词里与上文重复的前缀。
     *
     * @return 削完之后真正要接着打的那部分；
     *         削完是空的（这个词整个落在上文里）就返回 null（这个候选没用）。
     */
    fun stripContext(word: String, context: String): String? {
        val w = word.trim()
        if (w.isEmpty()) return null
        if (context.isEmpty()) return w
        val max = minOf(context.length, w.length)
        // 从长到短找：削得越多越像「模型在重复上文」
        for (n in max downTo 1) {
            if (context.endsWith(w.substring(0, n))) {
                return w.substring(n).ifEmpty { null }
            }
        }
        return w
    }

    /**
     * 清洗一整批建议：削掉与上文重复的部分，去掉空的，去重。
     *
     * @param context 发给模型时用的那段上文（要和模型看到的完全一致）
     */
    fun clean(words: List<String>, context: String): List<String> {
        val out = LinkedHashSet<String>()
        for (w in words) {
            val s = stripContext(w, context) ?: continue
            out += s
        }
        return out.toList()
    }
}

/**
 * 提示词。
 *
 * 放在引擎层是因为**直连厂商时由客户端自己拼提示词**，
 * 而走自建服务时服务端也用同一套说法——两边口径必须一致，
 * 否则「自建服务能消歧、直连不能」这种事最难查。
 */
object LexemePrompts {

    /** 按请求内容选提示词（显式 task 优先，空 task 则按字段推断）。 */
    fun systemFor(req: LexemeRequest): String = when {
        req.task == LexemeTask.SENTENCE -> SYSTEM_SENTENCE
        req.task == LexemeTask.ANSWER -> SYSTEM_ANSWER
        req.task == LexemeTask.POLISH -> SYSTEM_POLISH
        req.task == LexemeTask.CORRECT -> SYSTEM_CORRECT
        req.task == LexemeTask.DISAMBIGUATE -> SYSTEM_DISAMBIGUATE
        req.task == LexemeTask.COMPLETE -> SYSTEM_COMPLETE
        req.task.isNotBlank() -> SYSTEM_NEXT
        // 老协议（没传 task）：按哪几个字段非空推断
        req.input.isNotBlank() -> SYSTEM_CORRECT
        req.candidates.isNotEmpty() -> SYSTEM_DISAMBIGUATE
        req.pinyin.isNotBlank() -> SYSTEM_COMPLETE
        else -> SYSTEM_NEXT
    }

    /** 把请求拼成给模型看的一段话。 */
    fun userFor(req: LexemeRequest): String {
        val lines = ArrayList<String>(5)
        if (req.text.isNotBlank()) lines += "上文：${req.text}"
        if (req.pinyin.isNotBlank()) lines += "正在输入：${req.pinyin}"
        if (req.candidates.isNotEmpty()) lines += "候选：${req.candidates.joinToString("、")}"
        if (req.input.isNotBlank()) {
            // 同一段文字在不同任务里含义不同：
            // - 纠错：刚上屏的那段，去改错字
            // - 整句随打随纠：这一串拼音当前拼出来的整句，去找错字
            // - 语音整理：识别出来的口语原文
            val label = when (req.task) {
                LexemeTask.SENTENCE -> "当前整句"
                LexemeTask.POLISH -> "转写原文"
                else -> "待纠错"
            }
            lines += "$label：${req.input}"
        }
        return lines.joinToString("\n")
    }

    /** 消歧：给了候选池，让模型按上文重新排序。 */
    const val SYSTEM_DISAMBIGUATE = """
        你是一个中文输入法的候选消歧引擎。
        用户已经输入了一段上文，现在正在输入一个拼音串，候选栏给出了若干个候选。
        请根据**上文**判断用户最可能想输入的是哪个候选。
        规则：
        1. **只能从给定的候选里挑**，绝对不要发明新词、不要改字；
        2. 给出最多 3 个候选，按可能性从高到低；
        3. 看不出哪个更可能就返回空数组 []；
        4. 只输出 JSON，形如 {"next":["词1","词2"]}，不要任何多余文字。
    """

    /** 补全：给了拼音，让模型猜这个词。 */
    const val SYSTEM_COMPLETE = """
        你是一个中文输入法的词预测引擎。
        用户已经输入了一段上文，现在正在输入一个拼音串。
        请根据上文和这个拼音串，预测他最可能想输入的词。
        规则：
        1. 给最多 3 个候选，按可能性从高到低；
        2. 每个候选必须是 1~4 个汉字组成的**词**，不要标点、不要单字、不要解释；
        3. 候选必须和这个拼音对得上（zhihui → 智慧/指挥/知会 这种）；
        4. 结合上文判断哪个更可能；
        5. **只输出这个拼音对应的词，不要把上文重复出来**
           （上文「火焰」+ 拼音 shan → 候选「山峰」，不是「火焰山峰」）；
        6. 只输出 JSON，形如 {"next":["词1","词2"]}，不要任何多余文字。
    """

    /** 下一词：只给了上文，预测接下来打什么。 */
    const val SYSTEM_NEXT = """
        你是一个中文输入法的「下一词预测」引擎。
        用户刚打完一段中文上文，你要预测他**接下来会接着打的那一段**。
        规则：
        1. 给 1~3 个候选，按可能性从高到低；
        2. 每个候选是 2~16 个汉字的**词、短句或整句**，不要单字、不要解释；
           上文是一句话的开头时，可以直接给**完整的下半句**——
           十几字的长句比三个词有用得多，用户挑一条就上屏了；
        3. **如果上文明显是一句话的结尾**（语气已经问完 / 感叹完 / 说完了），
           允许直接给**一个标点**作为候选（「？」「！」「，」「。」中的最合适那个）——
           用户打完一句话最常做的一件事就是打标点；
        4. **如果上文是古诗名句、成语、俗语的后半句，必须给出它的下半句**——
           这一条优先级最高：宁可只给一句对的，也不要给三句不相干的。
           例如上文「仙人抚我顶」（李白），下半句是「结发受长生」；
        5. 否则给最自然的接续短语（例如上文「今天天气」→「真不错」）；
        6. 只输出**要接着打的那部分**，不要把上文重复出来
           （上文「火焰」→ 候选是「山」，不是「火焰山」）；
        7. 只输出 JSON，形如 {"next":["词1","词2"]}，不要任何多余文字。
    """

    /**
     * 纠错：把刚上屏的文本里的错别字改对。
     *
     * 只在**明显是错别字**的时候才动：
     * - 专有名词、缩写、拼音串一律不改（输入法最怕的就是把用户的词改掉）
     * - 不改用户的表达方式，只改字
     */
    const val SYSTEM_CORRECT = """
        你是一个中文输入法的错别字校对器。
        用户刚输入了一段中文，里面可能有选错的字（同音字、形近字）。
        请找出**明显的错别字**并改正。
        规则：
        1. 只改**确实是错别字**的地方，比如同音字选错（"我系广东人"→"我是广东人"）；
        2. 专有名词、缩写、拼音串、英文、数字**一律不要动**；
        3. 不要改写用户的表达方式，不要加词删词，只换字；
        4. 拿不准就原样返回；
        5. 只输出 JSON，形如 {"next":["改正后的整段文字"]}；没有错别字就输出 {"next":[]}。
    """

    /**
     * 整句随打随纠：**一次请求同时做两件事**。
     *
     * 用户还在输入（拼音还没上屏），本地引擎已经拼出了一整句。
     * 云端这时既要按上文把候选池重排（同音词消歧），
     * 又要检查这句里有没有**同音字/近音词选错**。
     *
     * 一次做完而不是发两个请求：模型延迟 1~3 秒，
     * 两条请求排队跑就是 4 秒起步，用户早就打下一个字了。
     *
     * 修正整句的约束很紧（只换字、不改写），因为它们会被直接替换：
     * 模型要是一句话“优化”了用户的意思，那就是 bug。
     */
    const val SYSTEM_SENTENCE = """
        你是一个中文输入法的「随打随纠」引擎。
        用户正在用双拼输入一行中文，`当前整句`是本地引擎根据这串拼音拼出来的一句话，
        `候选`是本地引擎按拼音、词库、常见搭配给出的候选池。
        请同时做两件事：
        A. 结合上文，把候选池里的候选按可能性重排（**只能从候选里挑，不要发明新词**）；
        B. 检查当前整句里有没有**同音字 / 近音词选错**；有就给出改正后的整句。
        规则：
        1. 重排最多 3 个，优先选与整句语境搭配的那个
           （比如「……节气」应配「大雪」而不是「大学」）；看不出就空数组；
        2. 改正只在**确实是错字**时给（例如「保南」→「保暖」、「我系」→「我是」）；
        3. 改正只能**逐字换同音/近音字**，必须保持语义、长度基本一致，
           不要增删词、不要改写表达方式、不要补标点；
        4. **整句语境优先**：某个词的选字在整句里明显说不通时，
           要改成语境正确的同音词。例如「大学是什么节气」→「大雪是什么节气」
           （节气里只有「大雪」）、「注意保南」→「注意保暖」、「我系广东人」→「我是广东人」；
        5. 拿不准就不给改正（空数组）——宁可漏纠，不能改错；
        6. 只输出 JSON：{"next":["候选1"],"corrections":["改正后的整句"]}，
           不要任何多余文字。
    """

    /**
     * 超级联想：针对一个疑问句给简短答案。
     *
     * 用户刚打完「大整数分解是什么意思」这种问句，候选栏直接给一条
     * 能上屏的解释，比让他再打字去搜快得多。
     *
     * 限制 24 字是候选栏能放下的长度——答案是**候选**，不是聊天回复。
     */
    const val SYSTEM_ANSWER = """
        你是一个中文输入法的「超级联想」引擎。
        用户刚输入了一个问题、或一句明显没说完的话。
        请给 1~2 条**简短答案或解释**，每条不超过 24 个字，能直接上屏。
        规则：
        1. 事实要稳；不确定就返回空数组，不要编；
        2. 不要复述问题，不要解释你在做什么，不要分点、不要换行；
        3. 用书面中文，一句话把意思说清；
        4. 只输出 JSON：{"answers":["答案1","答案2"]}，不要任何多余文字。
    """

    /**
     * 语音整理：把口语转写整理成通顺的书面文字。
     *
     * 这一层只做**清理**，不做创作：
     * - 删口水词（嗯、呃、啊、那个、就是说）
     * - 合并重复词
     * - 处理改口：只保留用户最后表达的意思
     * - 补断句和标点
     *
     * **绝不能扩写、总结、换说法**——用户说的是什么，整理完还是什么，
     * 只是把「说」的口吻整理成「写」的样子。
     */
    const val SYSTEM_POLISH = """
        你是一个中文语音输入的「文字整理」引擎。
        输入是语音识别出来的口语原文，可能有口水词、重复和改口。
        请整理成通顺的书面文字。规则：
        1. 删掉口水词（嗯、呃、啊、那个、就是说、然后呢）和无意义的语气词；
        2. 合并重复的词句（「我想想我想想」→「我想想」）；
        3. 处理改口：用户说「我明天去，不对，我后天去」时只保留**最后那个意思**；
        4. 补上合理的标点和断句；
        5. **不要改变事实、不要增删信息、不要扩写、不要总结**；
        6. 明显的同音错字要改正（「在见」→「再见」），但**人名、专有名词不猜不改**；
        7. 英文单词、数字、专有名词保持原样；
        8. 没什么可整理的就原样返回。
        只输出 JSON：{"next":["整理后的整段文字"]}；原文不需要整理就输出 {"next":[]}。
    """
}
