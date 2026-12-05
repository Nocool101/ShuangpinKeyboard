package com.shuangpin.engine

/**
 * **智能标点**：按已上屏的上下文，给出「这句话最可能该用哪个标点」。
 *
 * ## 为什么
 *
 * 打完一句话，用户十次有九次要紧接着打标点。当前做法是切到符号面板找——
 * 而标点选择本来就只看**语气**：「你是谁」后面跟 `？`、「太好了」后面跟 `！`。
 *
 * 所以这里在候选栏里直接摆一个合适的标点，点一下（或按空格）就上屏。
 *
 * ## 为什么用规则而不是大模型
 *
 * 1. **必须 0 延迟**：候选栏在每次上屏后立刻刷新，等一次网络往返就是空着。
 * 2. 标点是**封闭集合**，语气线索就是那几个句尾词，关键词表就够。
 * 3. 云端（如果开了）可以在下一词建议里顺带给出标点（见 [LexemePrompts.SYSTEM_NEXT]），
 *    这里给的是**离线也能用**的那一份。
 */
object Punctuation {

    /** 句尾已经是标点（或空白）时不再建议——连着打两个句号没有意义。 */
    private val SENTENCE_END = setOf(
        '。', '！', '？', '；', '…', '、', '，', '：', '～', '—',
        '”', '』', '】', ')', '）', '》', '〉',
        '.', '!', '?', ';', ',', ':', '\n', '\r',
    )

    /**
     * **多字疑问短语**：它们整体出现（落在句尾）时，这句话是在提问。
     *
     * 只放**两字以上**的：单字疑问（谁/哪/几/吗/呢/么）单独放在
     * [QUESTION_CHARS] 里，因为「天哪」的「哪」是感叹、不是疑问。
     */
    private val QUESTION_PHRASES = listOf(
        "为什么", "怎么样", "怎么办", "是不是", "有没有", "能不能", "可不可以",
        "好不好", "对不对", "行不行", "要不要", "什么时候", "什么地方", "多少",
        "多少钱", "什么", "怎么", "哪里", "哪儿", "几点", "如何", "何时", "是否",
    )

    /** 单字疑问：`吗` `呢` `谁`…… 出现就基本是问句。 */
    private val QUESTION_CHARS = listOf("谁", "哪", "几", "吗", "么", "呢")

    /**
     * **多字感叹短语**：整体出现才算感叹。
     *
     * 「天哪」必须先于单字疑问的 `哪` 判——「哪」在这里是语气词。
     */
    private val EXCLAIM_PHRASES = listOf(
        "太棒了", "真棒", "好棒", "厉害了", "太好了", "天哪", "救命", "辛苦了",
    )

    /**
     * **单字语气助词**：它们本身不表达语气，语气由**前面那个词**决定。
     *
     * 「你好啊」→ 感叹；「你怎么啦」→ 疑问。
     * 所以看到它们不能直接判感叹，要先看前面是不是一个疑问词。
     */
    private val EXCLAIM_CHARS = listOf("啊", "呀", "哇", "啦", "哟")

    /**
     * **没说完**线索：句尾是连词 / 介词，下一句还要接着讲，用逗号。
     */
    private val CONTINUE_TAILS = listOf(
        "以及", "而且", "但是", "不过", "因为", "所以", "如果", "虽然",
        "然后", "接着", "比如", "例如", "的话", "和", "与", "跟", "或",
    )

    /**
     * 给出一个标点建议。
     *
     * @param context 已上屏的文本（可以很长，只看句尾）
     * @return 建议的标点；**不该给的时候返回 null**：
     *   - 上下文的最后一个字符已经是标点 / 空白；
     *   - 上下文不是中文（英文句子后面加中文全角标点很怪）；
     *   - 上下文为空。
     */
    fun suggest(context: String): String? {
        if (context.isEmpty()) return null
        val last = context.last()
        // 已经是标点 / 空白 / 换行：不再叠一个
        if (last in SENTENCE_END || last.isWhitespace()) return null
        // 只对中文上下文生效（含扩展区汉字）
        if (last.code !in 0x4E00..0x9FFF && last.code !in 0x3400..0x4DBF) return null

        val tail = context.takeLast(MAX_TAIL)
        // ① 多字疑问短语
        if (QUESTION_PHRASES.any { tail.endsWith(it) }) return "？"
        // ② 「疑问词 + 语气助词」：「你怎么啦」——还是问句。
        //    必须先于单字感叹判，否则尾字「啦」会把整句判成感叹。
        if (EXCLAIM_CHARS.any { tail.endsWith(it) }) {
            val stem = tail.dropLast(1)
            if (QUESTION_PHRASES.any { stem.endsWith(it) } ||
                QUESTION_CHARS.any { stem.endsWith(it) }
            ) {
                return "？"
            }
        }
        // ③ 多字感叹短语：「天哪」在这里是感叹，不是疑问
        if (EXCLAIM_PHRASES.any { tail.endsWith(it) }) return "！"
        // ④ 单字疑问
        if (QUESTION_CHARS.any { tail.endsWith(it) }) return "？"
        // ⑤ 单字语气助词（前面已经确认不是疑问）
        if (EXCLAIM_CHARS.any { tail.endsWith(it) }) return "！"
        // ⑥ 连词收尾：话还没说完
        if (CONTINUE_TAILS.any { tail.endsWith(it) }) return "，"
        return "。"
    }

    /**
     * 只看这么多字符的句尾。
     *
     * 8 个字符足够覆盖最长的那几个线索词（「什么时候」4 个字），
     * 再长就只会把**句子中间**的词也扫进来（「我为什么这么想」的 `为什么`
     * 不该被当成问句尾巴——它不在末尾）。
     */
    private const val MAX_TAIL = 8
}
