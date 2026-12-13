package com.shuangpin.engine

import kotlin.math.roundToInt

/**
 * 第二阶段某个键位的解析结果。
 *
 * @param fin 显示用韵母；歧义未消解时形如 "ing/uai"
 * @param finals 该键位上的全部候选韵母（按音节表顺序）
 * @param syllable 该键位唯一确定的音节；无法唯一确定时为 null
 */
data class FinalHit(
    val fin: String,
    val finals: List<String>,
    val syllable: String?,
    /**
     * 声母那一部分的**拼音**（"xian" 的声母部分是 "x"；零声母是空串）。
     *
     * 用来判断「把这个音节截短之后是不是只剩声母」——
     * 是的话就该退回「半截音节」状态，用户接着按韵母键就能补上。
     */
    val initialPinyin: String = "",
    /**
     * 声母的**键位**（小鹤：zh→v、ch→i、sh→u）。零声母为 null。
     *
     * 退回「半截音节」时用它当 firstKey。
     */
    val initialKey: String? = null,
) {
    val isAmbiguous: Boolean get() = finals.size > 1
}

/**
 * 键面显示内容。
 *
 * @param big 主标签（声母位显示声母，韵母位显示韵母）
 * @param sub 副标签（声母位显示该键承载的常用韵母）
 * @param badge 键位字母角标（永远显示，用户要靠它找键）
 * @param dead 是否是当前状态下无效的键（灰掉）
 * @param accent 是否高亮（韵母位上可按的键）
 */
data class KeyFace(
    val big: String,
    val sub: String?,
    val badge: String?,
    val dead: Boolean,
    val accent: Boolean,
)

/**
 * 键面标签的计算。
 *
 * 放在引擎层而不是 View 里，有两个原因：
 * 1. 状态一变（按了声母 / 韵母），键面必须立刻换——这是纯逻辑，可以单测。
 *    之前标签在 layout 阶段算死存进 Key，结果按了声母键面根本不换：
 *    「按了声母还在韵母界面」「w 之后 o 键显示零」都是这个 bug。
 * 2. View 只负责画，不掺和规则。
 */
object KeyboardFaces {

    /** 算出某个键在当前状态下的显示内容。 */
    fun forKey(
        scheme: Scheme,
        stage: InputStage,
        finals: Map<String, FinalHit>,
        key: String,
        showFinals: Boolean = true,
    ): KeyFace {
        if (stage == InputStage.FINAL && showFinals) {
            val hit = finals[key]
            if (hit != null) {
                // 韵母位：主标签就是这个键在当前声母下的**韵母**（用户要读的就是它），
                // 键位字母放左上角角标——既不喧宾夺主，又能一眼找到要按哪个键。
                return KeyFace(
                    big = Display.finalLabel(hit.fin),
                    sub = null,
                    badge = key,
                    dead = false,
                    accent = true,
                )
            }
            // 无效键：整体变灰，主标签退成通用韵母提示
            return KeyFace(
                big = Display.initialSlotLabel(scheme, key),
                sub = null,
                badge = key,
                dead = true,
                accent = false,
            )
        }

        // 声母位：主标签是声母（对绝大多数键来说就等于字母本身）
        val initial = scheme.initialByKey[key]
        if (!showFinals) {
            // 不显韵母模式：主标签始终展示键位字母（含 u/i/v/a/e/o），
            // sh/ch/zh/零 与韵母提示下沉到副标签并以弱化样式绘制。
            val sub = when {
                ZERO_KEYS.contains(key) -> "零"
                initial == "zh" || initial == "ch" || initial == "sh" -> initial
                initial == "y" || initial == "w" -> "整体认读"
                else -> Display.initialSlotLabel(scheme, key)
            }
            return KeyFace(big = key, sub = sub, badge = null, dead = false, accent = false)
        }

        val big = when {
            ZERO_KEYS.contains(key) -> "零"
            initial == "zh" || initial == "ch" || initial == "sh" -> initial
            initial != null -> initial
            else -> key
        }
        val sub = when {
            ZERO_KEYS.contains(key) -> null
            initial == "y" || initial == "w" -> "整体认读"
            else -> Display.initialSlotLabel(scheme, key)
        }
        // 角标只在主标签不等于字母时才需要（zh/ch/sh/零/整体认读 那几个键）
        val badge = if (big != key) key else null
        return KeyFace(big = big, sub = sub, badge = badge, dead = false, accent = false)
    }
}

/**
 * 长词扩展（联想候选）。
 *
 * 用户输入「nihao」时，词库里除了「你好」，还有「你好吗」「你好啊」「你好毒」……
 * 这个对象负责把它们挖出来，作为**扩展候选**交给候选栏。
 *
 * ## 为什么必须做「词级」过滤
 *
 * 词库的键是**拼音串**，所以「以拼音为前缀」不等于「以词为前缀」：
 * - 「nihao」会命中「拟好草稿」「你号被盗了」——拼音撞了，词没撞
 * - 「shi」能命中 12791 条，里面有「诗艾娜」「世阿弥」「食案方丈」这种纯巧合
 *
 * 所以扩展词必须满足：**以该拼音串的某个基准词开头**（词级），而不是拼音撞了就收。
 *
 * ## 两条算法，自适应切换
 *
 * - **范围扫描**：扫「以 pinyin 为前缀」的所有行。能覆盖 +1~+3 音节的自然扩展
 *   （「nihao」→「你好吗」，「shijie」→「世界上」），代价 O(区间大小)
 * - **枚举下一个音节**：412 个音节各做一次精确二分，只覆盖 +1 音节，
 *   但代价极低（实测 200~520 μs）
 *
 * 区间小（几千行以内）走范围扫描；区间大（单音节前缀能上万行）走枚举兜底。
 */
object Extensions {

    /**
     * 分数下限。
     *
     * rime-ice 里 **27 分是「没有人工词频」的默认档**——全库 34 万条（43.6%）都是它。
     * 这些条目不是错词，但排序上永远沉底，塞进联想只会占位置。
     */
    const val MIN_SCORE = 27

    /** 范围扫描的最大行数，超过就改走枚举。 */
    const val MAX_SCAN = 4000

    /** 扩展词最多比基准词长几个字。 */
    const val MAX_EXTRA_CHARS = 3

    /** 默认返回多少个扩展。 */
    const val DEFAULT_LIMIT = 12

    /**
     * 找出 pinyin 的长词扩展。
     *
     * @param pinyin 已确定的拼音串（整句的已输入部分）
     * @return 按词频降序的扩展词，最多 limit 个
     */
    fun find(
        dictionary: Dictionary,
        syllables: List<String>,
        pinyin: String,
        limit: Int = DEFAULT_LIMIT,
    ): List<WordCand> {
        if (pinyin.isEmpty() || limit <= 0) return emptyList()

        // 基准词：这个拼音串在词库里的精确候选。
        // 词和字都要算——单音节（"hao"）在词表里没有词条，只有字，
        // 少了字表就一个扩展都出不来。
        val baseWords = buildList {
            addAll(dictionary.phraseCandidates(pinyin))
            addAll(dictionary.charCandidates(pinyin).map { it.text })
        }
        if (baseWords.isEmpty()) return emptyList()

        val range = dictionary.phrases.prefixRange(pinyin)
        if (range.isEmpty()) return emptyList()

        val out = ArrayList<WordCand>()

        if (range.count() <= MAX_SCAN) {
            // 区间不大，直接扫：能覆盖 +1~+3 音节的扩展。
            for (idx in range) {
                val c = dictionary.phrases.firstCandidateAt(idx) ?: continue
                if (accept(c, baseWords)) out.add(c)
            }
        } else {
            // 区间太大（单音节前缀能上万行），改走枚举：
            // 只取「正好多一个音节」的扩展，每个可能做一次精确二分。
            for (syl in syllables) {
                for (c in dictionary.phrases.candidates(pinyin + syl)) {
                    if (accept(c, baseWords)) out.add(c)
                }
            }
        }

        // 按词频降序。同分保持原有顺序（排序是稳定的）。
        out.sortByDescending { it.score }
        return out.take(limit)
    }

    /** 扩展词的准入条件：分数够、以某个基准词开头、且不比基准词长太多。 */
    private fun accept(cand: WordCand, baseWords: List<String>): Boolean {
        if (cand.score <= MIN_SCORE) return false
        val w = cand.text
        for (b in baseWords) {
            if (b.length >= w.length) continue          // 不能就是基准词本身
            if (!w.startsWith(b)) continue              // 必须是词级的前缀，不是拼音撞了
            if (w.length - b.length > MAX_EXTRA_CHARS) continue
            return true
        }
        return false
    }
}

/**
 * 候选的类别。
 *
 * 类别决定候选栏里的字号与颜色，也决定点选时的动作：
 * 词、整句、扩展都是「整条上屏」，单字是「取前面的音节 + 这个字」。
 */
enum class CandidateKind {
    /** 整句候选（分词后拼起来的那一整条） */
    SENTENCE,

    /** 整句的备选切分：同样是等长的整句，是重排模型能发挥的地方 */
    SENTENCE_ALT,

    /** 词候选：整串命中、分出来的词 */
    WORD,

    /**
     * **分组候选**：某一组音节能打出来的**词**。
     *
     * 打一长串拼音（「北风卷地白草折」= bei feng juan di bai cao zhe）时，
     * 整句只是**一种**可能。用户真正要挑的是「北风」那一段——
     * 它能换成什么，得摆在**它那一组的位置**上，
     * 否则一路翻到后面全是「白草折」的备选，前面的词没处挑
     * （用户反馈「滑动选词要从前面选起」）。
     *
     * 候选栏于是按组往后排：
     *
     * ```
     *   北风卷地白草折          ← 整句
     *   北风 被封 背风 …        ← 第一组（beifeng）的词
     *   背 杯 被 北 风 封 丰    ← 第一组的字
     *   卷地 涓滴 …             ← 第二组（juandi）的词
     *   …
     * ```
     *
     * 组内**词优先**：词比字准，先给词再给字。
     */
    GROUP,

    /** 长词扩展（联想）：词库里有、但没被分词选中的更长词 */
    EXTENSION,

    /**
     * 自动纠错候选。
     *
     * 拼音打错了（zh/z、ch/c、sh/s 搞混之类），按近音变体在词库里
     * 找到了一个**明显更常用**的词——它排在候选栏最前面，
     * 按空格就上屏它（这就是「自动」）。
     */
    CORRECTION,

    /**
     * 云端下一词建议。
     *
     * 不是引擎算出来的——是云端模型根据上文预测的「接下来该打什么词」，
     * 所以它不属于引擎的候选装配，只在 App 层插进候选栏。
     */
    NEXT_WORD,

    /**
     * 云端给的**整句纠错建议**。
     *
     * 不是候选词，是「你刚上屏的这句有个错别字，改成这样」的完整句子。
     * 做成候选栏里的一个 chip（点一下才改），
     * 免得大模型擅自改用户的原话。
     *
     * 和上面的 [CORRECTION] 是两回事：
     * - `CORRECTION`：**本地**拼音容错（用户这串拼音打错了，引擎换近音再查词库）
     * - `CORRECTION_TEXT`：**云端**整句纠错（已上屏的中文里有错别字，大模型改）
     */
    CORRECTION_TEXT,

    /**
     * **输入过程中的整句修正**（云端）。
     *
     * 用户还在打拼音、这一串还没上屏，大模型结合上文发现
     * 「当前整句」里有同音字选错了（「注意保南」→「注意保暖」），
     * 就把改正版摆进候选栏。
     *
     * 和 [CORRECTION_TEXT] 的区别：
     * - `CORRECTION_TEXT`：**已上屏**的文字有错，点了要删掉重写；
     * - `CORRECTION_SENTENCE`：**还没上屏**的拼音缓冲，点了直接整句上屏。
     */
    CORRECTION_SENTENCE,

    /**
     * **智能标点**：根据已上屏的上下文挑出来的那个标点（「你是谁」→「？」）。
     *
     * 不是词，也不是候选句子——它就是**一下能上屏的标点**。
     * 单独一类是为了：
     * - 空格键能认出它（没滑选时按空格上屏它，而不是把空格真的打成空格）；
     * - 样式上跟候选词区分开。
     *
     * 规则在 [Punctuation]。
     */
    PUNCT,

    /** 单字候选 */
    CHAR,

    /**
     * **用户自学习词**。
     *
     * 用户自己打出来过的词——词库里根本没有的也行
     * （游戏专有名词「炼气士」、人名、缩写……）。
     *
     * 打过一次之后再打同样的拼音，它就排在候选栏**第一位**。
     * 见 [UserDict]。
     */
    USER,

    /**
     * **剪贴板内容**。
     *
     * 用户刚复制的那段文字，直接摆在候选栏里：
     * 点一下上屏，或者按空格上屏。
     *
     * 它不是候选词（用户没在打拼音），所以单独一类——
     * 样式上跟别的候选区分开，用户一眼知道「这是剪贴板，不是候选」。
     */
    CLIPBOARD,

    /**
     * **附加推荐**：Emoji / 日期 / 公式。
     *
     * 不是词候选：用户没在打拼音，而是上文需要一点「顺手能上屏」的东西。
     * 全部由本地规则算（见 [Extras]），0 延迟。点一下整条上屏。
     */
    EXTRA,

    /**
     * **超级联想的答案 / 解释**。
     *
     * 用户刚打完一个问句（「大整数分解是什么意思」），大模型给一条
     * 能直接上屏的简短答案。它不是词候选，也不是整句纠错——
     * 单独一类，样式上标一个 💡，用户一眼知道「这是答案，不是候选」。
     */
    ANSWER,
}

/**
 * 候选栏里的一项。
 *
 * @param promoted 是否被云端「按上文消歧」提到了前面。
 *                 它只是个标记，不改变候选本身的类别——
 *                 被提升的词还是词、还是整句，只是排序变了、样式上给个提示。
 * @param pinyin 单字候选属于**哪个音节**（别的候选是 null）。
 *               候选栏在字上面标出这个拼音，用户才知道这个字是哪来的，
 *               点它就能单独改那个音节。
 */
data class Candidate(
    val text: String,
    val kind: CandidateKind,
    val promoted: Boolean = false,
    val pinyin: String? = null,
    /**
     * 是不是**整串精确命中**——这一串拼音本身就是词库里的一个词
     * （"xianrenfuwoding" → 「仙人抚我顶」）。
     *
     * 这是**最强的信号**：比任何分词结果都强，
     * 所以它排第一，而且**不参与端侧重排**——
     * 端侧模型只见过常用词，碰到生僻的整词反而会把它排下去
     * （用户明明打对了 "xianrenfuwoding"，却被排成「现任服我定」）。
     */
    val exact: Boolean = false,
    /**
     * 是不是**靠上文选出来的**候选。
     *
     * 「上一块 + 当前拼音」在词库里正好是一个词（"jie" + "guo" → 「结果」），
     * 于是这一轮的尾巴「果」被提到最前面。
     *
     * 这是**词库给的硬证据**（不是模型猜的），所以它不参与端侧重排——
     * 模型没见过这个词，让模型排就等于把它排到后面去。
     */
    val context: Boolean = false,
    /**
     * **分组候选**：它属于第几组（0 起）。-1 = 不分组。
     *
     * 候选栏按这个分组画分隔线——用户一眼看得出
     * 「这批是「北风」那组的，下一批是「卷地」那组的」。
     */
    val group: Int = -1,
    /**
     * **分组候选**：上屏时要**一起带上的前缀文字**（前面几组的默认文字）。
     *
     * 用户直接点第二组的词时，第一组还没挑过——
     * 得用它的默认文字（分词结果里的那个词）垫上，
     * 否则上屏出来是「卷地」，前面少一截。
     */
    val prefix: String = "",
    /**
     * **分组候选**：这一条吃掉**几个音节**。
     *
     * 剩下的拼音留在会话里继续选（见 [InputSession.commitPrefix]）。
     * 0 = 不是分组候选（整条上屏）。
     */
    val consumed: Int = 0,
)

/**
 * 候选栏的内容装配。
 *
 * 放在引擎层而不是 App 层，是因为**它不只是一段 UI 排版**：
 * 候选的顺序、每类各取多少、去重规则，都是「这个输入法给出什么候选」的
 * 定义本身。端侧模型评估要拿的就是这份定义——
 * 装配逻辑放在 App 里，评估用的候选池就和用户看到的对不上了。
 */
object Candidates {

    /** 词候选取几个（整串命中与分词各一批）。 */
    const val MAX_PHRASE = 5

    /** 长词扩展取几个。 */
    const val MAX_EXTENSION = 12

    /**
     * 单字候选取几个。
     *
     * 实测：单字占了整个候选池的 **86%**（中位 27 个，最大 146 个）——
     * 因为它是最后一个音节的**全部**候选字，尾部全是生僻字。
     * 不限流的话候选栏会有中位 34 个候选（9 页），没人愿意翻。
     * 限到 12 个之后中位降到 16 个（4 页），而常用的字本来就在前面。
     */
    /**
     * 单字候选最多给多少个。
     *
     * 24 是因为现在**每个音节**都要给字（用户要能选到前面的音节），
     * 两个音节各 12 个正好；音节更多时每个音节分到 4~8 个。
     */
    const val MAX_CHAR = 24

    /**
     * 一组里最多给几个**词**。
     *
     * 词库里的同音词其实不多（「beifeng」7 个），给多了全是冷门词。
     * 6 个够用户挑的了。
     */
    const val MAX_GROUP_WORD = 6

    /**
     * 整句的备选切分给几个。
     *
     * 每条备选都是**等长**整句（一个音节一个字），所以它们同时是：
     * - 用户的「另一种切法」选择
     * - 重排模型的候选池（等长候选越多，模型越有东西可排）
     */
    const val MAX_SENTENCE_ALT = 5

    /**
     * **整串精确命中的词频分低于它，纠错候选就顶到前面。**
     *
     * 道理：用户打错的那串拼音，在词库里常常**也有命中**——
     * 「智慧」打成「zihui」，词库里查得到「自会」（55 分）。
     * 那不是用户想打的，可它是「整串精确命中」，排在前面就把纠错压住了，
     * 于是「自动纠错」并不自动（用户得滑一下才生效）。
     *
     * 但用户**打对了**的时候，整串命中往往是个常用词（分高），
     * 这时候不该被纠错候选顶掉。
     *
     * 所以用词频分当「这个精确命中有多可信」的代理：
     * 分低 = 冷门词 = 更可能是错打出来的 → 让纠错顶上去；
     * 分高 = 常用词 = 更可能是用户故意打的 → 精确命中照旧在前。
     *
     * **阈值 50**：用户反馈「自会」(55 分) 这类还是压着纠错，要划一下才生效。
     * 提到 50 之后 55 分的「自会」照旧在前（≥50），
     * 但 40~49 分的冷门词会让位给纠错候选。
     *
     * 代价（实测）：正确输入里被纠错顶掉的从 0% 涨到约 2%——
     * 也就是每 50 次「打对了」会有 1 次上屏的是近音词而不是原词。
     * 换来的好处是错打时空格命中 +1.5pp。
     */
    const val HOIST_MAX_SCORE = 50

    /**
     * 装配候选栏内容。
     *
     * 顺序：**用户自学习词 →（条件）自动纠错 → 整串命中 → 整句
     * → 分组候选（组1的词 → 组1的字 → 组2的词 → 组2的字 → …）
     * → 备选整句 → 整串其它命中 → 分出来的词 → 长词扩展**。
     *
     * 用户自学习词排最前：那是用户**明确打出来过**的东西，
     * 没有任何候选比它更贴近用户此刻的意图。
     *
     * 自动纠错**可能**插到整串命中前面——条件见 [HOIST_MAX_SCORE]。
     *
     * **分组候选紧跟在整句后面**：用户往右滑第一下就该看到
     * 「北风」那组能挑什么，而不是先翻过一堆备选整句
     * （用户反馈「滑动选词要从前面选起」）。
     * 组内词优先：词比字准。
     *
     * @param includeCorrections 是否带上「自动纠错」候选。
     *        **默认关**——端侧模型评估用的候选池必须是固定的，
     *        纠错候选会改变池子的构成，混进去基线就没法比了。
     *        App 端显式打开。
     * @param userDict 用户自学习词库。默认取引擎上挂的那个（评估端是 null）。
     * @param contextPinyin **上一块已上屏内容**的拼音（null = 没有上文）。
     * @param contextText 上一块已上屏内容的文字。
     *
     * 这两个参数用来做**跨界组合**：上一块「结」（jie）+ 这一轮「guo」，
     * 在词库里正好是「结果」——于是这一轮该给的是「果」，不是词频最高的「过」。
     * 详见 [Context]。
     *
     * @param maxGroupWord 一组里最多给几个词（见 [MAX_GROUP_WORD]）。
     */
    fun build(
        engine: PinyinEngine,
        session: InputSession,
        maxPhrase: Int = MAX_PHRASE,
        maxExtension: Int = MAX_EXTENSION,
        maxChar: Int = MAX_CHAR,
        maxGroupWord: Int = MAX_GROUP_WORD,
        includeCorrections: Boolean = false,
        userDict: UserDict? = engine.userDict,
        contextPinyin: String? = null,
        contextText: String? = null,
    ): List<Candidate> {
        // `out` 最后一步会被「上下文选词」重排一次，所以是 var
        var out: List<Candidate> = ArrayList<Candidate>()
        // 去重：整句、词、扩展、单字四层经常重叠
        // （比如整句就是"你"，字表第一位也是"你"）
        val seen = HashSet<String>()
        // 词库是 @Volatile 的，中间换库就地对不上了——一次查拿齐。
        val dictionary = engine.dictionary

        val effPending = session.effectivePending
        val syllables = session.effectiveSyllables
        val halfInitial = session.tentativeInitial
        if (syllables.isEmpty()) {
            return if (halfInitial != null) {
                buildInitialOnly(engine, session, halfInitial, maxPhrase, maxChar, userDict)
            } else {
                emptyList()
            }
        }
        val effPinyin = session.effectivePinyin
        val baseOut = buildForSyllables(
            engine = engine,
            session = session,
            effPending = effPending,
            syllables = syllables,
            effPinyin = effPinyin,
            maxPhrase = maxPhrase,
            maxExtension = maxExtension,
            maxChar = maxChar,
            maxGroupWord = maxGroupWord,
            includeCorrections = includeCorrections,
            userDict = userDict,
            contextPinyin = contextPinyin,
            contextText = contextText,
        )
        if (halfInitial == null || session.insertAt != effPending.size) return baseOut
        return prependTrailingInitial(
            engine = engine,
            session = session,
            effSyllables = syllables,
            effPinyin = effPinyin,
            halfInitial = halfInitial,
            baseOut = baseOut,
            maxPhrase = maxPhrase,
            userDict = userDict,
        )
    }

    private fun buildForSyllables(
        engine: PinyinEngine,
        session: InputSession,
        effPending: List<FinalHit>,
        syllables: List<String>,
        effPinyin: String,
        maxPhrase: Int,
        maxExtension: Int,
        maxChar: Int,
        maxGroupWord: Int,
        includeCorrections: Boolean,
        userDict: UserDict?,
        contextPinyin: String?,
        contextText: String?,
    ): List<Candidate> {
        var out: List<Candidate> = ArrayList<Candidate>()
        val seen = HashSet<String>()
        val dictionary = engine.dictionary

        // ⓪ 用户自学习词：用户**明确点过**的词排最前（按最近选择顺序）。
        // 词库里没有的词（「炼气士」）也能进候选栏——这正是自学习词库的意义。
        //
        // 以前这里会把「跟词库 top 一模一样的条目」丢掉，理由是「学整句时顺手记的、重复」。
        // 但用户明确从候选栏里点过它，那就该按他的选择顺序排第一：
        // 打 nihaoma 点过「你好吗」，下次它必须第一——哪怕词库里本来就有它
        //（用户反馈「选择你好吗，再打还是你号码」）。
        //
        // 默认上屏（空格打第一候选）**不再学习**（见 App 层的 commitTopCandidate），
        // 所以不会把每个常用词都变成 USER 候选。
        if (userDict != null) {
            for (entry in userDict.lookup(effPinyin)) {
                if (entry.word.isEmpty()) continue
                if (seen.add(entry.word)) out += Candidate(entry.word, CandidateKind.USER)
            }
        }

        // ⓪b **整串精确命中**：这一串拼音本身就是词库里的一个词
        //    （"xianrenfuwoding" → 「仙人抚我顶」）
        //
        //    它是很强的信号——比任何分词结果都强。
        //    引擎自己的 commitTop() 也是这么选的（整串命中优先于分词）。
        //
        //    **但它可能就是「错打出来的冷门词」**：
        //    「智慧」打成「zihui」，词库里查得到「自会」——
        //    那不是用户想打的，可它是「整串精确命中」，
        //    排在纠错前面就把纠错压住了（空格上屏的是第一条）。
        //    所以纠错候选可以顶到它前面——条件见 [HOIST_MAX_SCORE]。
        //
        //    一次查拿齐文本和分数（词库是 @Volatile 的，中间换库就地对不上了）。
        val exactCand = dictionary.phrases.top(effPinyin)
        // **单音节只认单字**。
        //
        // 词库按「连写」建索引：「西安」（xi'an）的键是 "xian"，
        // 和单音节 xian（先/现/县）撞在一起。用户打一个音节 xian 时，
        // 精确命中会把「西安」顶到第一位——看起来像输入法把单字打成了词
        // （用户反馈「打 xian 候选区显示西安，应该显示单字」）。
        //
        // 单音节输入 → 要单字；想打「西安」应该打**两个音节**（xi + an）。
        // 多音节时词库的整串命中照旧（那才是整句候选价值的来源）。
        val exactText = exactCand?.text?.takeIf {
            effPending.size > 1 || it.length == 1
        }
        val exactScore = if (exactText != null) exactCand?.score ?: 0 else 0

        // ① 自动纠错：拼音打错了？把更像的词提上来。
        // 用户按空格就上屏它，这就是「自动」。
        //
        // 这里只纠**整串**（这一串拼音本身就是词库里的一个词时）。
        // **长句里的错字由 [Corrections] 负责**——那个计算不便宜，
        // 放在后台跑（见 App 层），结果到了再补进候选栏。
        val corrections = if (includeCorrections) {
            Typos.corrections(dictionary, engine.table, syllables)
        } else {
            emptyList()
        }

        // 精确命中先「占位」去重集合：同一个词既是精确命中又是纠错候选时，
        // 保留「精确命中」这个身份（它的标记更准）。
        val exactTaken = exactText != null && seen.add(exactText)

        // 纠错候选也占位（去重）
        val correctionItems = ArrayList<Candidate>(corrections.size)
        for (corr in corrections) {
            if (seen.add(corr.word)) {
                correctionItems += Candidate(corr.word, CandidateKind.CORRECTION)
            }
        }

        val ctxText = contextText?.takeIf { it.isNotEmpty() }.orEmpty()
        val ctxSentenceWords = if (syllables.size > 1) {
            engine.segmentWords(syllables, contextPrefix = ctxText)
        } else {
            emptyList()
        }
        val sentence = if (syllables.size <= 1) {
            session.effectiveSentence
        } else {
            ctxSentenceWords.joinToString("")
        }
        val contextOverrodeExact = exactText != null &&
            exactText.length <= 3 &&
            ctxText.isNotEmpty() &&
            !dictionary.bigrams.isEmpty() &&
            sentence.isNotEmpty() &&
            sentence != exactText

        // **条件置顶**：纠错候选压过整串命中，当且仅当
        //   - 整串命中不存在（打错成了词库里根本没有的东西），或者
        //   - 整串命中的词频分低于 HOIST_MAX_SCORE（是个冷门词，更可能是错打出来的）
        val hoistCorrections = correctionItems.isNotEmpty() &&
            (exactText == null || exactScore < HOIST_MAX_SCORE)

        if (hoistCorrections) out += correctionItems
        if (contextOverrodeExact && seen.add(sentence)) {
            out += Candidate(sentence, CandidateKind.SENTENCE, context = true)
        }
        if (exactTaken) {
            out += Candidate(exactText.orEmpty(), CandidateKind.SENTENCE, exact = !contextOverrodeExact)
        }
        if (!hoistCorrections) out += correctionItems

        // ①c **单音节：用户挑过的那个字排第一**
        //
        // 单音节的「整句」就是词库首字（`guo` → 「过」），它在 ② 里会占住第一条。
        // 偏好字（「果」）只能排在它后面——用户还是得滑一格，那这条偏好就没解决问题。
        //
        // **只处理单音节**：多音节整句里的单字片段不能跟着偏好走（
        // 否则用户挑过一次生僻字，整句候选会全跑偏，见 [candidateCharListPreferred]）。
        if (session.tentativeZeroSyllable == null && effPending.size == 1) {
            val syl = effPending[0].syllable
            if (syl != null) {
                // **用户选过的单字按「最近选择」顺序全部排在最前**
                //（用户要求：第一个是上次选的，第二个是上上次选的……）。
                // exact 标记让它们不参与端侧重排（模型会把刚选过的字排下去）。
                for (p in engine.charPreference?.lookup(syl).orEmpty()) {
                    if (p in engine.candidateCharList(syl) && seen.add(p)) {
                        out += Candidate(p, CandidateKind.CHAR, pinyin = syl, exact = true)
                    }
                }
            }
        }

        // ② 整句候选（分词后拼起来）
        val sentenceSpans = if (sentence.isNotEmpty() && effPending.size >= 4) {
            engine.segmentWordSpans(syllables, contextPrefix = ctxText)
        } else {
            emptyList()
        }
        val pureLongIdioms = sentenceSpans.isNotEmpty() && sentenceSpans.all { it.count >= 4 }
        if (sentence.isNotEmpty() && seen.add(sentence)) {
            out += Candidate(sentence, CandidateKind.SENTENCE, exact = pureLongIdioms)
        }
        if (session.tentativeZeroSyllable != null && effPending.size == 1) {
            val syl = effPending[0].syllable
            if (syl != null) {
                for (p in engine.charPreference?.lookup(syl).orEmpty()) {
                    if (p in engine.candidateCharList(syl) && seen.add(p)) {
                        out += Candidate(p, CandidateKind.CHAR, pinyin = syl, exact = true)
                    }
                }
            }
        }

        // ③ **分组候选**：按音节分组，一组一组往后排。
        //
        // 「北风卷地白草折」（bei feng juan di bai cao zhe）这种长句，
        // 整句只是**一种**可能。用户要挑的是「北风」那一段——
        // 它能换成什么，得摆在**它那一组的位置**上，
        // 否则一路翻到后面全是「白草折」的备选，前面的词没处挑
        // （用户反馈「滑动选词要从前面选起」）。
        //
        // 组内**词优先**：词比字准，先给词再给字。
        //
        // 分组 = 分词结果（[SegmentUnit]）：「bei feng」一组、「juan di」一组。
        // 每组给：这一组拼音串在词库里的命中（+ 分词结果本身），然后是组里每个音节的字。
        val groups = engine.segmentGroups(syllables)
        if (groups.isNotEmpty()) {
            // 每个音节分到几个字：总数摊平，谁也不挨饿
            // （以前是「最后一个音节的字排前面」，前面的音节分不到——
            //   现在按组从前往后排，谁也不该挨饿。）
            val syllableCount = groups.sumOf { it.syllables.size }.coerceAtLeast(1)
            val perSyllable = (maxChar / syllableCount).coerceAtLeast(1)
            var charCount = 0
            for ((gi, g) in groups.withIndex()) {
                val groupEnd = g.start + g.syllables.size
                val groupPrefix = defaultPrefix(groups, g.start) { syl ->
                    engine.candidateCharList(syl).firstOrNull().orEmpty()
                }

                // 这一组的**词**：分词结果本身 + 词库里这一串拼音的其它命中
                var wordCount = 0
                val groupWords = ArrayList<String>()
                groupWords += g.word
                groupWords += engine.phraseCandidates(g.syllables.joinToString(""))
                for (w in groupWords) {
                    if (w.isEmpty() || wordCount >= maxGroupWord) continue
                    if (!seen.add(w)) continue
                    out += Candidate(
                        text = w,
                        kind = CandidateKind.GROUP,
                        group = gi,
                        prefix = groupPrefix,
                        consumed = groupEnd,
                    )
                    wordCount++
                }

                // 这一组的**字**：组里每个音节的候选字
                for ((si, syl) in g.syllables.withIndex()) {
                    if (syl.isEmpty()) continue
                    val sylIndex = g.start + si
                    var taken = 0
                    for (s in engine.candidateCharListPreferred(syl)) {
                        if (charCount >= maxChar || taken >= perSyllable) break
                        if (!seen.add(s)) continue
                        out += Candidate(
                            text = s,
                            kind = CandidateKind.CHAR,
                            pinyin = syl,
                            group = gi,
                            // 这个字前面那几个音节的默认文字
                            prefix = defaultPrefix(groups, sylIndex) { s2 ->
                                engine.candidateCharList(s2).firstOrNull().orEmpty()
                            },
                            consumed = sylIndex + 1,
                        )
                        charCount++
                        taken++
                    }
                }
            }
        }

        // ④ 整句的备选切分（等长候选）——重排模型能发挥的地方
        val altSentences = if (syllables.size > 1) {
            engine.segmentSentences(syllables, contextPrefix = ctxText)
        } else {
            session.effectiveAlternativeSentences
        }
        for (alt in altSentences) {
            if (seen.add(alt)) out += Candidate(alt, CandidateKind.SENTENCE_ALT)
        }

        // ⑤ 整串在词库里的其它命中
        for (word in session.effectivePhraseCandidates.take(maxPhrase)) {
            if (seen.add(word)) out += Candidate(word, CandidateKind.WORD)
        }

        // ⑥ 分出来的各个词
        val wordList = if (syllables.size > 1) ctxSentenceWords else session.effectiveSegmentWords
        for (word in wordList.take(maxPhrase)) {
            if (seen.add(word)) out += Candidate(word, CandidateKind.WORD)
        }

        // ⑦ 长词扩展（联想）：「你好」之外再给「你好吗」「你好啊」
        for (cand in engine.extensions(effPinyin, maxExtension)) {
            if (seen.add(cand.text)) out += Candidate(cand.text, CandidateKind.EXTENSION)
        }

        // ⑧ **上下文选词**（跨界组合）：上一块 + 当前拼音在词库里是一个词
        //    → 命中的那条提到最前面。
        //
        //    「结」（jie）+「guo」→ 词库里的「结果」→ 这一轮该给「果」，
        //    而不是词频最高的「过」。
        //
        //    **不用等模型**：一次二分查找（2 μs），按完键立刻就是对的。
        //    端侧重排排不了单字候选（图的输入不接受零行），
        //    云端消歧要 500 ms 防抖 + 一次大模型往返——都太慢。
        if (contextPinyin != null && contextText != null) {
            val tails = Context.boundaryCandidates(
                dictionary = dictionary,
                prevPinyin = contextPinyin,
                prevText = contextText,
                curPinyin = effPinyin,
                curSyllables = effPending.size,
            )
            if (tails.isNotEmpty()) {
                out = promoteContext(tails, out)
            } else if (effPending.size == 1) {
                val syl = effPending[0].syllable
                if (syl != null && engine.charPreference?.lookup(syl).isNullOrEmpty()) {
                    val bigramChar = Context.bigramBoundaryChar(dictionary, contextText, syl)
                    if (bigramChar != null) {
                        out = promoteContext(listOf(bigramChar), out)
                    }
                }
            }
        }
        return out
    }

    /**
     * 只按了一个声母（尚未输入韵母）时的联想候选：
     * 用户词库前缀命中 + 该声母下最高频单字 + 高频词组 + 其余常见单字。
     */
    private fun buildInitialOnly(
        engine: PinyinEngine,
        session: InputSession,
        halfInitial: String,
        maxPhrase: Int,
        maxChar: Int,
        userDict: UserDict?,
    ): List<Candidate> {
        val out = ArrayList<Candidate>()
        val seen = HashSet<String>()
        val dictionary = engine.dictionary

        for (entry in lookupUserPrefix(userDict, "", halfInitial)) {
            if (seen.add(entry.word)) out += Candidate(entry.word, CandidateKind.USER)
        }

        val chars = topCharsForInitial(engine, session, halfInitial, maxChar)
        val firstChar = chars.firstOrNull()
        if (firstChar != null && seen.add(firstChar.first)) {
            out += Candidate(firstChar.first, CandidateKind.SENTENCE)
        }

        val phrases = dictionary.phrases.topForInitial(
            initial = halfInitial,
            limit = (maxPhrase * 2).coerceAtLeast(12),
        ) { dictionary.charRankScore(it) }
        for (p in phrases) {
            if (p.text.length >= 2 && seen.add(p.text)) {
                out += Candidate(p.text, CandidateKind.EXTENSION)
            }
        }

        for ((ch, syl) in chars) {
            if (seen.add(ch)) out += Candidate(ch, CandidateKind.CHAR, pinyin = syl)
        }
        return out
    }

    /**
     * 已有完整音节 + 末尾新按了一个声母（如 `kan` + `j`）时的整句/整词联想。
     *
     * 优先给出「全串 + 声母」命中的词（`kanj` → 「看见」），其次尝试末尾音节拼上声母
     * （`wo` + `kanj` → 「我看见」），再附带基础句拼接该声母常用字，最后保留原候选。
     */
    private fun prependTrailingInitial(
        engine: PinyinEngine,
        session: InputSession,
        effSyllables: List<String>,
        effPinyin: String,
        halfInitial: String,
        baseOut: List<Candidate>,
        maxPhrase: Int,
        userDict: UserDict?,
    ): List<Candidate> {
        val dictionary = engine.dictionary
        val legalSyllables = session.finals.values.mapNotNull { it.syllable }.distinct()
        val head = ArrayList<Candidate>()
        val seen = HashSet<String>()

        for (entry in lookupUserPrefix(userDict, effPinyin, halfInitial)) {
            if (seen.add(entry.word)) head += Candidate(entry.word, CandidateKind.USER)
        }

        val direct = dictionary.phrases.topForPrefixInitial(
            prefix = effPinyin,
            initial = halfInitial,
            legalSyllables = legalSyllables,
            preferredLen = effSyllables.size + 1,
            limit = maxPhrase.coerceAtLeast(8),
        ) { dictionary.charRankScore(it) }
        for (p in direct) {
            if (seen.add(p.text)) {
                head += Candidate(p.text, CandidateKind.SENTENCE)
            }
        }

        if (effSyllables.size >= 2) {
            val tailWindow = minOf(2, effSyllables.size - 1)
            for (len in tailWindow downTo 1) {
                val prefixCount = effSyllables.size - len
                val prefixWords = engine.segmentWords(effSyllables.subList(0, prefixCount)).joinToString("")
                if (prefixWords.isEmpty()) continue
                val tailPinyin = effSyllables.subList(prefixCount, effSyllables.size).joinToString("")
                val tailHits = dictionary.phrases.topForPrefixInitial(
                    prefix = tailPinyin,
                    initial = halfInitial,
                    legalSyllables = legalSyllables,
                    preferredLen = len + 1,
                    limit = 6,
                ) { dictionary.charRankScore(it) }
                for (t in tailHits) {
                    val combined = prefixWords + t.text
                    if (seen.add(combined)) {
                        head += Candidate(combined, CandidateKind.EXTENSION)
                    }
                }
            }
        }

        val baseSentence = baseOut.firstOrNull { it.kind == CandidateKind.SENTENCE }?.text
            ?: session.effectiveSentence
        if (baseSentence.isNotEmpty()) {
            val tailChars = topCharsForInitial(engine, session, halfInitial, limit = 4)
            for ((ch, _) in tailChars) {
                val combined = baseSentence + ch
                if (seen.add(combined)) {
                    head += Candidate(combined, CandidateKind.EXTENSION)
                }
            }
        }

        if (head.isEmpty()) return baseOut
        val merged = ArrayList<Candidate>(head.size + baseOut.size)
        merged.addAll(head)
        for (c in baseOut) {
            if (seen.add(c.text)) merged += c
        }
        return merged
    }

    private fun lookupUserPrefix(
        userDict: UserDict?,
        prefix: String,
        initial: String,
        limit: Int = 6,
    ): List<UserEntry> {
        if (userDict == null || initial.isEmpty()) return emptyList()
        val fullPrefix = prefix + initial
        val excludeH = initial.length == 1 && (initial[0] == 'z' || initial[0] == 'c' || initial[0] == 's')
        val out = ArrayList<UserEntry>(limit)
        for (entry in userDict.all()) {
            if (entry.pinyin.length <= fullPrefix.length) continue
            if (!entry.pinyin.startsWith(fullPrefix)) continue
            if (excludeH && entry.pinyin[fullPrefix.length] == 'h') continue
            out += entry
            if (out.size >= limit) break
        }
        return out
    }

    private fun topCharsForInitial(
        engine: PinyinEngine,
        session: InputSession,
        halfInitial: String,
        limit: Int,
    ): List<Pair<String, String>> {
        val legalSyllables = session.finals.values.mapNotNull { it.syllable }.distinct()
        val scored = ArrayList<Triple<String, String, Int>>()
        val dictionary = engine.dictionary
        for (syl in legalSyllables) {
            if (!syl.startsWith(halfInitial)) continue
            val prefs = engine.charPreference?.lookup(syl).orEmpty()
            for (p in prefs.take(2)) {
                scored += Triple(p, syl, Int.MAX_VALUE / 2)
            }
            for (c in dictionary.charCandidates(syl).take(2)) {
                if (c.score <= 0 && scored.size >= limit) continue
                scored += Triple(c.text, syl, c.score)
            }
        }
        return scored
            .sortedByDescending { it.third }
            .distinctBy { it.first }
            .take(limit)
            .map { it.first to it.second }
    }

    /**
     * 前 [count] 个音节的「默认文字」。
     *
     * 整组取分词结果里的那个词（北风），半组取每个音节的最高频字。
     *
     * 为什么需要它：用户在候选栏里点**第二组**的词时，第一组还没挑过——
     * 得用它的默认文字垫上，否则上屏出来是「卷地」，前面少一截。
     *
     * @param defaultChar 某个音节的默认字（拿不到就是空串）。
     */
    private fun defaultPrefix(
        groups: List<WordSpan>,
        count: Int,
        defaultChar: (String) -> String,
    ): String {
        if (count <= 0) return ""
        val sb = StringBuilder()
        for (g in groups) {
            val end = g.start + g.syllables.size
            if (g.start >= count) break
            val take = (count - g.start).coerceAtMost(g.syllables.size)
            if (take <= 0) continue
            if (take == g.syllables.size && g.word.length == g.syllables.size) {
                // 整组：取分词结果里的那个词（比逐字拼更像用户要的）
                sb.append(g.word)
            } else {
                // 半组：逐音节取最高频字
                for (i in 0 until take) sb.append(defaultChar(g.syllables[i]))
            }
            if (end >= count) break
        }
        return sb.toString()
    }

    /**
     * 把**上下文命中**的候选提到最前面。
     *
     * 只提**最高频的那一条**：「jieguo」在词库里还有「结过」（46 分），
     * 那是冷门词，不该跟「结果」（76 分）一起顶上来。
     *
     * 命中的那条标上 [Candidate.context]——它是词库给的硬证据，
     * 不该被端侧重排模型排到后面去（模型没见过这个词）。
     */
    private fun promoteContext(tails: List<String>, items: List<Candidate>): List<Candidate> {
        val head = tails.firstOrNull() ?: return items
        val idx = items.indexOfFirst { it.text == head }
        if (idx < 0) {
            // 候选池里没有它（生僻字被限流掉了）→ 补一条进去
            return listOf(Candidate(head, CandidateKind.WORD, context = true)) + items
        }
        val out = ArrayList<Candidate>(items.size)
        out += items[idx].copy(context = true)
        for ((i, item) in items.withIndex()) {
            if (i != idx) out += item
        }
        return out
    }

    /**
     * 把「优先词」提到最前面。
     *
     * 云端按上文消歧之后会给出一个优先顺序，这里把它套到候选上。
     *
     * 两条规矩：
     * 1. **只在候选池里的词算数**——云端要是给出了池子外的词，
     *    说明它跑偏了（或者引擎不支持这个词），直接丢掉，
     *    绝不能把一个用户按不出来的词塞进候选栏。
     * 2. 没被点名的候选保持原顺序（稳定排序）。
     *
     * @param preferred 优先词，按可能性从高到低
     */
    fun promote(preferred: List<String>, items: List<Candidate>): List<Candidate> {
        if (preferred.isEmpty() || items.isEmpty()) return items
        val rank = HashMap<String, Int>()
        for ((i, text) in preferred.withIndex()) {
            if (text.isNotEmpty() && !rank.containsKey(text)) rank[text] = i
        }
        if (rank.isEmpty()) return items
        val hit = items.filter { rank.containsKey(it.text) }
        if (hit.isEmpty()) return items
        val rest = items.filter { !rank.containsKey(it.text) }
        // 命中的按云端给的顺序排，没命中的保持原顺序接在后面
        val promoted = hit.sortedBy { rank[it.text] ?: Int.MAX_VALUE }
            .map { it.copy(promoted = true) }
        return promoted + rest
    }
}

/**
 * 分词出来的一个**词单元**。
 *
 * @param pinyin 这个词覆盖的拼音串
 * @param word 这个词
 * @param syllables 这个词覆盖的音节（逐个）
 * @param start 它在整串音节里的起始下标
 */
data class SegmentUnit(
    val pinyin: String,
    val word: String,
    val syllables: List<String>,
    val start: Int,
)

/**
 * 分词出来的一个**词**（带它在 DP 里的贡献分）。
 *
 * @param word 这个词
 * @param syllables 它覆盖的音节
 * @param start 它在整串音节里的起始下标
 * @param count 它覆盖几个音节
 * @param score 它在词库里的分数
 * @param edgeScore 它在 DP 里贡献的分（词频 + 长词加分 − 分词罚分）
 */
data class WordSpan(
    val word: String,
    val syllables: List<String>,
    val start: Int,
    val count: Int,
    val score: Int,
    val edgeScore: Int,
)

/**
 * 双拼引擎。
 *
 * 核心职责：**在第二阶段就把歧义解掉**。
 *
 * 普通双拼里 9 个键（k/s/x/l/o/v/y/t/r）各自对应两个韵母，用户按下去是盲赌。
 * 这里利用「声母一旦确定，合法韵母集合也随之确定」这一事实，
 * 只保留能组成合法音节的那个韵母——用户按下的键永远是对的。
 */
class PinyinEngine(
    val scheme: Scheme,
    val table: SyllableTable,
    initialDictionary: Dictionary = Dictionary(emptyMap(), PhraseStore.EMPTY),
) {
    /**
     * 词典。
     *
     * 词库有上百万条，手机上必须放后台线程加载、加载完再整体替换，
     * 所以这里用 volatile 而不是构造参数。
     */
    @Volatile
    var dictionary: Dictionary = initialDictionary

    /**
     * **用户自学习词库**。
     *
     * 挂着它，候选装配就会把用户打过的词提到最前面（见 [Candidates.build]）。
     * 评估端不挂（null），候选池才是固定的，基线才可比。
     */
    @Volatile
    var userDict: UserDict? = null

    /**
     * **单字偏好**：音节 → 用户主动选过的字。
     *
     * 跟 [userDict] 分开：那个学「两个及以上字的词」，这个学单字。
     * 挂在引擎上，候选栏的单字段和选字面板会把它挑过的字提到前面
     * （见 [candidateCharListPreferred]）。
     */
    @Volatile
    var charPreference: CharPreference? = null

    /**
     * 给定第一键，算出所有合法的第二键。
     *
     * @return 第二键 -> 解析结果。键的顺序即音节表顺序，天然按常用度排列。
     */
    fun resolveFinals(firstKey: String): Map<String, FinalHit> {
        val out = LinkedHashMap<String, FinalHit>()

        // 零声母走自己的二段表
        if (ZERO_KEYS.contains(firstKey)) {
            scheme.zeroStage[firstKey]?.forEach { (secondKey, entry) ->
                out[secondKey] = FinalHit(
                    fin = entry.fin,
                    finals = listOf(entry.fin),
                    syllable = entry.syllable,
                    // 零声母不贡献拼音（「ai」整体就是韵母「ai」）
                    initialPinyin = "",
                    initialKey = null,
                )
            }
            return out
        }

        val initial = scheme.initialByKey[firstKey] ?: return out
        val finals = table.finalsByInitial[initial] ?: return out

        // 按键位分组：同一个键位上的多个韵母在这里被唯一化
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (fin in finals) {
            val key = scheme.finals[fin] ?: continue
            groups.getOrPut(key) { mutableListOf() }.add(fin)
        }

        for ((key, list) in groups) {
            out[key] = FinalHit(
                fin = list.joinToString("/"),
                finals = list,
                // 歧义已由音节合法性消解，取首个（合法）韵母对应的音节
                syllable = table.byInitialFinal["$initial|${list[0]}"],
                initialPinyin = initialPinyinOf(initial),
                initialKey = firstKey,
            )
        }

        // **w 的第二种切法**。
        //
        // 拼音规则里 `w` 是 `u` 的改写（wan 的韵母是 **uan**，标准小鹤编码 `wr`），
        // 所以 `yw_finals.txt` 把 wan 解析成了 uan。
        // 但用户看到「声母 w」之后会去找韵母表里的 **an**（`j` 键）——
        // 真机反馈「按完声母 w，韵母 an 是灰色的按不下去」。
        //
        // 两个都放出来：按 `r` 的是标准小鹤，按 `j` 的跟用户直觉一致，
        // 都指向同一个音节 wan（`session.pinyin` 是全拼，学习/联想不会分叉）。
        if (initial == "w") {
            val wan = table.byInitialFinal["w|uan"]
            val aliasKey = scheme.finals["an"]
            if (wan != null && aliasKey != null && !out.containsKey(aliasKey)) {
                out[aliasKey] = FinalHit(
                    fin = "an",
                    finals = listOf("an"),
                    syllable = wan,
                    initialPinyin = initial,
                    initialKey = firstKey,
                )
            }
        }
        return out
    }

    /**
     * 给定第一键与第二键，解析选中的韵母/音节。
     *
     * 先查 [finals] 里的固定键位；对于零声母入口（a/e/o），额外兼容两字母零声母音节的
     * 全拼第二字母（ai=a+i、an=a+n、ao=a+o、ei=e+i、en=e+n、ou=o+u），
     * 让习惯标准小鹤直输或使用「不显韵母」盲打时都能直接打出，同时不改变视觉韵母位的固定展示。
     */
    fun resolveFinalHit(
        firstKey: String?,
        secondKey: String,
        finals: Map<String, FinalHit>,
    ): FinalHit? {
        finals[secondKey]?.let { return it }
        if (firstKey != null && ZERO_KEYS.contains(firstKey)) {
            val syl = firstKey + secondKey
            if (table.zeroSyllables[syl] == syl) {
                return FinalHit(
                    fin = syl,
                    finals = listOf(syl),
                    syllable = syl,
                    initialPinyin = "",
                    initialKey = null,
                )
            }
        }
        return null
    }

    /**
     * 声母那一部分的拼音。
     *
     * 「zh/ch/sh」是两个字母，其余是一个字母——声母的拼音就是它自己。
     */
    private fun initialPinyinOf(initial: String): String = initial

    /**
     * 全拼 -> 双拼编码。
     *
     * @return 两键编码；无法编码时返回空串。
     */
    fun encode(syllable: String): String {
        val parsed = table.parse(syllable)
        val initial = parsed.initial
            ?: return scheme.zeroInitialCodes[parsed.final] ?: ""

        val initialKey = scheme.initials[initial] ?: initial
        val finalKey = scheme.finals[parsed.final] ?: return ""
        return initialKey + finalKey
    }

    /**
     * 双拼编码 -> 全拼音节。
     *
     * 这是「编码可逆」的保证：任何能打出来的两键码都能反解回音节。
     */
    fun decode(code: String): String? {
        if (code.length != 2) return null
        val firstKey = code[0].toString()
        val hit = resolveFinalHit(firstKey, code[1].toString(), resolveFinals(firstKey)) ?: return null
        return hit.syllable
    }

    /** 音节的候选字（按频率降序）。 */
    fun candidateChars(syllable: String): String = dictionary.charsOf(syllable)

    /**
     * 字 → 首选音节（懒加载，只给「学习」用，不参与候选）。
     *
     * 多音字先撞到哪个音节就看 `chars` 的遍历顺序，够用就行。
     */
    private val charSyllableMap: Map<String, String> by lazy {
        val out = HashMap<String, String>(8192)
        for ((syl, cands) in dictionary.chars) {
            for (c in cands) {
                if (c.text.length == 1 && !out.containsKey(c.text)) out[c.text] = syl
            }
        }
        out
    }

    /**
     * 一段中文 → 拼音串（字表里没有的字跳过）。
     *
     * 语音、手点联想这些**不是用拼音打出来**的文字，要学进用户词库
     * 就得先反查出拼音。只用于学习：多音字取到哪个音不重要，
     * 重要的是下次用户用键盘打同一串拼音时这段文字能排到前面。
     */
    fun pinyinOfText(text: String): String {
        if (text.isEmpty()) return ""
        val sb = StringBuilder(text.length * 2)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val ch = String(Character.toChars(cp))
            charSyllableMap[ch]?.let { sb.append(it) }
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /**
     * 音节的候选字，**一个汉字一个元素**。
     *
     * 要逐字处理（候选栏、选字面板）就用这个：
     * [candidateChars] 返回的是连写字符串，按 UTF-16 码元切会把
     * 扩展区的字（𫘪 这种）劈成两个乱码。
     */
    fun candidateCharList(syllable: String): List<String> = dictionary.charList(syllable)

    /**
     * 音节的候选字，**把用户选过的字提到前面**。
     *
     * 只用在「候选栏的单字段」和「选字面板」——这两个地方是用户**正在挑字**，
     * 他上次挑的那个就该先出现。
     *
     * ⚠ **「默认首字」一律不能用它**：整句垫底、前缀补齐、分组切分都靠
     * [candidateCharList] 的第一个字。用户挑过一次生僻字之后，如果默认首字也
     * 跟着变成生僻字，整句候选会全部跑偏（「今天天气」变成「今天天⋯」）。
     */
    fun candidateCharListPreferred(syllable: String): List<String> {
        val base = dictionary.charList(syllable)
        val pref = charPreference ?: return base
        val picked = pref.lookup(syllable)
        if (picked.isEmpty()) return base
        // 只上浮**确实在本音节候选里**的字。不在的可能是词库换过了，直接忽略。
        val hoisted = ArrayList<String>(picked.size)
        for (p in picked) {
            if (base.contains(p) && !hoisted.contains(p)) hoisted += p
        }
        if (hoisted.isEmpty()) return base
        val out = ArrayList<String>(base.size)
        out += hoisted
        for (b in base) {
            if (!hoisted.contains(b)) out += b
        }
        return out
    }

    /** 拼音串对应的词（最高频的那个）。 */
    fun phraseFor(pinyin: String): String? = dictionary.phraseOf(pinyin)

    /**
     * 拼音串对应的最高频词的**分数**（没有命中就是 0）。
     *
     * 分数 = `round(log2(权重)*4)`，越大越常用。
     * 候选栏用它判断「这个精确命中有多可信」（见 [Candidates.HOIST_MAX_SCORE]）。
     */
    fun phraseScoreFor(pinyin: String): Int = dictionary.phrases.top(pinyin)?.score ?: 0

    /** 拼音串对应的全部候选词，按词频降序。 */
    fun phraseCandidates(pinyin: String): List<String> = dictionary.phraseCandidates(pinyin)

    /**
     * 长词扩展（联想候选）。
     *
     * 输入「nihao」时，除了「你好」还能挖出「你好吗」「你好啊」「你好毒」……
     */
    fun extensions(pinyin: String, limit: Int = Extensions.DEFAULT_LIMIT): List<WordCand> =
        Extensions.find(dictionary, table.syllables, pinyin, limit)

    /**
     * **本地下一词预测**（见 [Context.nextWords]）。
     *
     * 刚上屏「结」，它就给出「果」「婚」这些接下来最可能接的字——
     * 全部来自词库，1 ms 内出结果，不用等云端。
     */
    fun nextWords(
        prevPinyin: String,
        prevText: String,
        limit: Int = Context.DEFAULT_NEXT_LIMIT,
    ): List<String> = Context.nextWords(dictionary, table.syllables, prevPinyin, prevText, limit)

    /**
     * 把音节序列切成词——「整句」能力的基础。
     *
     * 输入法的整句本质上就是两件事：把用户敲的音节切成词，再把词拼成句子。
     * 这里用经典的 DP：
     * - 候选来自词库（拼音串 -> 词），单音节且词库没有时回退到最高频的字
     * - 打分 = 词频分数 + 长词加分 - 分词罚分
     *
     * 纯 unigram 打分有天然局限（分不出「会回去」和「会回去」的上下文差别），
     * 但实测集上准确率已经 ~87%。要再往上得接 n-gram / LSTM 整句模型。
     */
    fun segmentWords(syllables: List<String>, contextPrefix: String = ""): List<String> {
        val useBigram = !dictionary.bigrams.isEmpty()
        val limit = if (useBigram) SENTENCE_WORDS_BEAM else 1
        val spanCands = if (useBigram) SENTENCE_WORDS_SPAN_CANDS else 1
        return segmentPaths(syllables, limit, perSpanLimit = spanCands, contextPrefix = contextPrefix)
            .firstOrNull()?.words ?: emptyList()
    }

    /**
     * 分词结果，**带上每个词覆盖的音节**。
     *
     * 返回 `(拼音切片, 词)`：拼音切片是这些音节拼起来的拼音串。
     *
     * 用户自学习词库靠它把「我打出来的这一句」拆成一个个词去记：
     * 「我想吃饭」记成 `woxiang→我想` + `chifan→吃饭`，
     * 下次只打「chifan」就能直接出「吃饭」。
     *
     * 词长和音节数对不上的（词库里有极少数这种怪词）会被跳过——
     * 对不上就不知道这个词对应哪几个音节，记了也是错的。
     */
    fun segmentUnits(syllables: List<String>): List<Pair<String, String>> =
        segmentUnitSpans(syllables).map { it.pinyin to it.word }

    /**
     * 分词结果，**带上每个词覆盖的音节列表**。
     *
     * [segmentUnits] 只给「拼音切片 + 词」；
     * 这里多给了音节本身和起始下标——
     * 逐词纠错要拿这个词的音节单独去纠（见 [Candidates]），
     * 提交前缀要知道这个词覆盖了几个音节（见 [InputSession.commitPrefix]）。
     */
    fun segmentUnitSpans(
        syllables: List<String>,
        maxWordSyllables: Int = Int.MAX_VALUE,
        contextPrefix: String = "",
    ): List<SegmentUnit> {
        val useBigram = !dictionary.bigrams.isEmpty()
        val limit = if (useBigram) SENTENCE_WORDS_BEAM else 1
        val spanCands = if (useBigram) SENTENCE_WORDS_SPAN_CANDS else 1
        val path = segmentPaths(
            syllables,
            limit = limit,
            maxWordSyllables = maxWordSyllables,
            perSpanLimit = spanCands,
            contextPrefix = contextPrefix,
        ).firstOrNull() ?: return emptyList()
        val out = ArrayList<SegmentUnit>()
        var idx = 0
        for (i in path.words.indices) {
            val word = path.words[i]
            val count = path.counts.getOrNull(i) ?: break
            val end = (idx + count).coerceAtMost(syllables.size)
            if (word.length == count && end > idx) {
                out += SegmentUnit(
                    pinyin = syllables.subList(idx, end).joinToString(""),
                    word = word,
                    syllables = syllables.subList(idx, end).toList(),
                    start = idx,
                )
            }
            idx = end
            if (idx >= syllables.size) break
        }
        return out
    }

    /**
     * **分组用的切分**：把音节序列切成「一段一个词」的组。
     *
     * 跟 [segmentUnitSpans] 的区别：**每个词最多 [GROUP_MAX_WORD_SYLLABLES] 个音节**。
     *
     * ## 为什么分组要另切一遍
     *
     * 长句在词库里常常有整句的词条——「北风卷地白草折」就是一个。
     * 组句的 DP 偏好**少切几个词**（每个词罚 120 分），于是整句成了一个词，
     * 分组就退化成**一组**——候选栏里除了整句还是整句，
     * 用户想改「北风」那一段都改不了（用户反馈「滑动选词要从前面选起」）。
     *
     * 限了词长之后，它会切成 北风 | 卷地 | 白草 | 折 这样一组一组，
     * 用户就能从前往后一段一段挑。
     *
     * 4 个音节是折中：成语、诗句大多在 4 个以内，
     * 再长的（7 个音节的一整句）就该切开看了。
     */
    fun segmentGroups(syllables: List<String>): List<WordSpan> {
        val spans = segmentWordSpans(syllables, GROUP_MAX_WORD_SYLLABLES)
        val out = ArrayList<WordSpan>()
        for (span in spans) {
            if (span.word.length == span.count) {
                // 一个词 = 一组
                out += span
            } else {
                // 字数跟音节数对不上（词库里有「西安」这种一个音节两个字的词条）
                // → 这一段按音节拆开：组只是「一段一起给候选」，
                //   拆成单音节组，用户照样能逐个字挑。
                for ((i, syl) in span.syllables.withIndex()) {
                    out += WordSpan(
                        word = candidateCharList(syl).firstOrNull().orEmpty(),
                        syllables = listOf(syl),
                        start = span.start + i,
                        count = 1,
                        score = 0,
                        edgeScore = 0,
                    )
                }
            }
        }
        return out
    }

    /**
     * 分词结果，**带上每个词在 DP 里的贡献分**。
     *
     * 跟 [segmentUnitSpans] 的区别：
     * - 这里**不跳过**「字数跟音节数对不上」的词（词库里有「西安」这种
     *   一个音节对应两个字的词条）——跳过它们的话音节就对不上了；
     * - 多了 [WordSpan.edgeScore]：这个词在 DP 里贡献了多少分，
     *   长句纠错要靠它判断「纠正之后是不是真的更好了」。
     */
    fun segmentWordSpans(
        syllables: List<String>,
        maxWordSyllables: Int = Int.MAX_VALUE,
        contextPrefix: String = "",
    ): List<WordSpan> {
        val useBigram = !dictionary.bigrams.isEmpty()
        val limit = if (useBigram) SENTENCE_WORDS_BEAM else 1
        val spanCands = if (useBigram) SENTENCE_WORDS_SPAN_CANDS else 1
        val path = segmentPaths(
            syllables,
            limit = limit,
            maxWordSyllables = maxWordSyllables,
            perSpanLimit = spanCands,
            contextPrefix = contextPrefix,
        ).firstOrNull() ?: return emptyList()
        val out = ArrayList<WordSpan>()
        var idx = 0
        for (i in path.words.indices) {
            val word = path.words[i]
            val count = path.counts.getOrNull(i) ?: break
            val end = (idx + count).coerceAtMost(syllables.size)
            val score = path.candScores.getOrNull(i) ?: 0
            out += WordSpan(
                word = word,
                syllables = syllables.subList(idx, end).toList(),
                start = idx,
                count = count,
                score = score,
                edgeScore = score + LONG_BONUS * (count - 1) - WORD_PENALTY,
            )
            idx = end
            if (idx >= syllables.size) break
        }
        return out
    }

    /**
     * 整句的 N-best 切分。
     *
     * [segmentWords] 只给出一条最优切分，于是**等长候选几乎总是只有一条**——
     * 而这正是重排模型发挥不了的原因（实测：每条用例的等长候选中位只有 1 个，
     * 只有 24.4% 的用例有 2 个以上，详见 PROGRESS「端侧模型评估」）。
     *
     * 这里给出前 K 条不同切分。因为**一个音节对应一个字**，每条切分出来的整句
     * 长度都等于音节数，所以它们天然是**等长候选**——既能当用户的备选，
     * 也能交给重排模型排序。
     */
    fun segmentSentences(
        syllables: List<String>,
        limit: Int = Candidates.MAX_SENTENCE_ALT,
        contextPrefix: String = "",
    ): List<String> {
        if (limit <= 0 || syllables.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        // 第一条严格保持与原有最优切分完全一致
        val best = segmentWords(syllables, contextPrefix).joinToString("")
        if (best.isNotEmpty()) out.add(best)
        if (out.size >= limit) return out.toList()
        // 除了切分边界备选，每个跨度多取几个同音候选词，让端侧重排模型能选到长句里的同音词
        for (path in segmentPaths(syllables, limit * 4, perSpanLimit = SENTENCE_ALT_SPAN_CANDS, contextPrefix = contextPrefix)) {
            val sent = path.sentence
            if (sent.length == syllables.size) out.add(sent)
            if (out.size >= limit) break
        }
        return out.toList()
    }

    /** 一条切分路径。 */
    private data class Path(
        val score: Int,
        val words: List<String>,
        val counts: List<Int>,
        /** 每个词在词库里的分数（长词加分、分词罚分还没算）。 */
        val candScores: List<Int> = emptyList(),
    ) {
        val sentence: String get() = words.joinToString("")
    }

    /**
     * DAG 上的 K-best DP。
     *
     * 边权可加，所以**前驱的 K-best 一定够用**：前 K 名之外的前缀，
     * 配同一条后缀只会得到更差的完整路径，不可能挤进前 K。
     *
     * 同分时保持到达顺序（稳定排序），与原来单最优 DP 的并列处理一致——
     * 所以 [segmentWords] 的结果不变。
     */
    private fun segmentPaths(
        syllables: List<String>,
        limit: Int,
        maxWordSyllables: Int = Int.MAX_VALUE,
        perSpanLimit: Int = 1,
        contextPrefix: String = "",
    ): List<Path> {
        val n = syllables.size
        if (n == 0 || limit <= 0) return emptyList()
        val bigrams = dictionary.bigrams
        val hasBigrams = !bigrams.isEmpty()

        // 每个位置保留 K 条最优路径
        val best = arrayOfNulls<MutableList<Path>>(n + 1)
        best[0] = mutableListOf(Path(0, emptyList(), emptyList()))

        for (j in 1..n) {
            val bucket = ArrayList<Path>()
            for (i in 0 until j) {
                // 词长上限：分组切分时用它把「整句一个词」这种退化切法挡掉
                if (j - i > maxWordSyllables) continue
                val prev = best[i] ?: continue
                val key = syllables.subList(i, j).joinToString("")
                val cands = candidatesFor(key, j - i, perSpanLimit)
                if (cands.isEmpty()) continue
                for (cand in cands) {
                    val edge = cand.score + LONG_BONUS * (j - i - 1) - WORD_PENALTY
                    for (p in prev) {
                        val bigramBoost = if (hasBigrams) {
                            val prevText = if (i == 0) contextPrefix else p.sentence
                            bigrams.collocationBoost(prevText, cand.text, isEnd = (j == n)).roundToInt()
                        } else {
                            0
                        }
                        bucket.add(
                            Path(
                                p.score + edge + bigramBoost,
                                p.words + cand.text,
                                p.counts + (j - i),
                                p.candScores + cand.score,
                            )
                        )
                    }
                }
            }
            if (bucket.isEmpty()) continue
            bucket.sortByDescending { it.score }
            best[j] = if (perSpanLimit > 1) {
                val topScore = bucket[0].score
                val dedup = LinkedHashMap<String, Path>(bucket.size)
                for (p in bucket) {
                    if (topScore - p.score > MAX_ALT_SCORE_DROP) break
                    dedup.putIfAbsent(p.sentence, p)
                }
                dedup.values.take(limit).toMutableList()
            } else {
                bucket.take(limit).toMutableList()
            }
        }
        return best[n] ?: emptyList()
    }

    /** 整句候选。 */
    fun sentence(syllables: List<String>): String =
        segmentWords(syllables).joinToString("")

    private fun candidatesFor(key: String, syllableCount: Int, maxCands: Int): List<WordCand> {
        if (maxCands <= 1) return listOfNotNull(candidateFor(key, syllableCount))
        val phrases = dictionary.phrases.candidates(key)
            .filter { it.text.length == syllableCount }
            .take(maxCands)
        if (phrases.isNotEmpty()) return phrases
        if (syllableCount == 1) {
            return dictionary.charCandidates(key)
                .take(maxCands)
                .map { WordCand(it.text, it.score - CHAR_FALLBACK_PENALTY) }
        }
        return emptyList()
    }

    private fun candidateFor(key: String, syllableCount: Int): WordCand? {
        val top = dictionary.phrases.top(key)
        if (top != null) {
            if (top.text.length == syllableCount) return top
            // 词库按连写建索引，单音节可能撞上双字词（如 jie -> 饥饿、xian -> 西安），
            // 必须保证字数等于音节数，否则会把整句长度撑乱并挤掉整句候选。
            val exactLen = dictionary.phrases.candidates(key).firstOrNull { it.text.length == syllableCount }
            if (exactLen != null) return exactLen
        }
        if (syllableCount == 1) {
            val c = dictionary.charCandidates(key).firstOrNull() ?: return null
            return WordCand(c.text, c.score - CHAR_FALLBACK_PENALTY)
        }
        return null
    }

    companion object {
        /** 长词每多覆盖一个音节额外加分，鼓励组成词而不是逐字切。 */
        const val LONG_BONUS = 10

        /** 启用本地 n-gram 时句解码每个位置保留的束宽度。 */
        private const val SENTENCE_WORDS_BEAM = 8

        /** 启用本地 n-gram 时句解码每个词位考虑的同音词上限。 */
        private const val SENTENCE_WORDS_SPAN_CANDS = 4

        /** 备选整句生成时每个词位最多取几个同音候选（供端侧重排模型挑选）。 */
        private const val SENTENCE_ALT_SPAN_CANDS = 4

        /** 备选整句与最优 DP 分数差超过此阈值时不再保留，防止把长成语/诗句拆成无关碎片。 */
        private const val MAX_ALT_SCORE_DROP = 75

        /**
         * **分组切分**时，一个词最多几个音节。
         *
         * 组句的 DP 偏好少切词（每个词罚 120 分），长句在词库里又有整句的词条，
         * 于是「北风卷地白草折」会被当成**一个**词——分组就退化成一组，
         * 用户没法一段一段挑。限了词长，它才会切成 北风 | 卷地 | 白草 | 折。
         */
        const val GROUP_MAX_WORD_SYLLABLES = 4

        /** 每个词的罚分 discouraging 过度切分。参数由 tools/segment_eval.mjs 网格搜出来。 */
        const val WORD_PENALTY = 120

        /** 词库里没有、只能退回单字时的额外罚分。 */
        private const val CHAR_FALLBACK_PENALTY = 20
    }
}

/** 由 ImeData 构造指定方案的引擎。 */
fun ImeData.engine(schemeId: String): PinyinEngine {
    val scheme = schemes[schemeId] ?: error("未知方案：$schemeId")
    return PinyinEngine(scheme, table, dictionary)
}

/** 输入会话的阶段。 */
enum class InputStage {
    /** 声母位：等待第一个键 */
    INITIAL,

    /** 韵母位：等待第二个键 */
    FINAL,

    /** 音节已定：等待选字/上屏 */
    SYLLABLE,
}

/**
 * 上滑删除的结果——删掉了什么。
 *
 * 留着是为了能撤销：下滑撤销要把删掉的音节原样放回去。
 */
data class SwipeRemoval(
    /** 被删掉的完整音节（退成半截音节时也记着——撤销要还原**整个**音节）。 */
    val syllable: FinalHit? = null,
    /** 被丢掉的半截音节：声母键（没有则为 null）。 */
    val partialFirstKey: String? = null,
    /** 被丢掉的半截音节：这一声母下的候选韵母。 */
    val partialFinals: Map<String, FinalHit> = emptyMap(),
)

/**
 * 整轮输入的**状态快照**。
 *
 * 「上滑停顿 = 删掉所有已输入的拼音」要用它来撤销——
 * 一次删掉的是**整轮**，不是一格，恢复时得整个恢复。
 */
data class InputSnapshot(
    val pending: List<FinalHit>,
    val firstKey: String?,
    val finals: Map<String, FinalHit>,
    val stage: InputStage,
    val insertAt: Int,
    val caret: Int,
)

/**
 * 输入会话状态机。
 *
 * 与原型 index.html 的 state 结构一一对应，
 * 便于逐条对照行为。
 */
class InputSession(private val engine: PinyinEngine) {

    var stage: InputStage = InputStage.INITIAL
        private set

    var firstKey: String? = null
        private set

    var finals: Map<String, FinalHit> = emptyMap()
        private set

    /** 本轮已输入的音节序列（用于词组匹配）。 */
    val pending: MutableList<FinalHit> = mutableListOf()

    /**
     * **下一个音节插在 [pending] 的哪个位置**（0..pending.size）。
     *
     * 正常情况下 == pending.size（在末尾接着打）。
     *
     * 用户把光标点到拼音中间时它会 < pending.size——
     * 接着打的键插在那儿，后面已经打好的音节（`pending[insertAt..]`）跟在后头。
     * 这就是「拼音打错了，点一下就能改」的实现。
     */
    var insertAt: Int = 0
        private set

    /**
     * **光标在预编辑区里的字符偏移**。
     *
     * 默认在末尾（= [composingText].length）。
     * 用户点了拼音中间它就会变小——这时退格删的是**光标前面那个字**，
     * 不是最后一个字。
     */
    var caret: Int = 0
        private set

    /**
     * 本轮**已经提交掉**的部分。
     *
     * 分组选择是**一段一段提交**的：选完「北风」提交一次，
     * 「卷地」再提交一次……每段提交只知道自己那一段。
     * 攒起来的整句得在这儿记着——
     * 不然学到词库里的只有「北风」「卷地」两个碎片，
     * 整句「北风卷地百草折」没人记得，
     * 下次打同样的拼音，候选第一个还是词库里的「北风卷地白草折」
     * （用户反馈）。
     */
    private val committedSyllables = ArrayList<String>()
    private val committedText = StringBuilder()

    /** 本轮已提交部分的音节（分组选择攒整句时用）。 */
    val roundCommittedSyllables: List<String> get() = committedSyllables

    /** 本轮已提交部分的文字（分组选择攒整句时用）。 */
    val roundCommittedText: String get() = committedText.toString()

    /** 已上屏文本。 */
    var committed: String = ""
        private set

    /** 当前拼音串，如 "nihao"。 */
    val pinyin: String get() = pending.joinToString("") { it.syllable ?: "" }

    /**
     * 当前是否处于「零声母单韵母（a/e/o）待定」状态：
     * 刚按完第一键（a/e/o），可先在句子/单字里展示对应单韵母候选并直接上屏；
     * 若继续按第二键（如 a+a、a+n、a+j、e+e），则正常转入完整音节。
     */
    val tentativeZeroSyllable: String?
        get() = if (stage == InputStage.FINAL && firstKey in ZERO_KEYS) {
            firstKey?.takeIf { engine.table.zeroSyllables[it] == it }
        } else {
            null
        }

    /**
     * 当前是否处于「非零声母已按、韵母待定」状态（如刚按下 k、j、sh）。
     * 返回声母拼音（如 "k"、"j"、"sh"）；零声母或非 FINAL 阶段返回 null。
     */
    val tentativeInitial: String?
        get() {
            if (stage != InputStage.FINAL) return null
            val fk = firstKey ?: return null
            if (ZERO_KEYS.contains(fk)) return null
            return engine.scheme.initialByKey[fk] ?: fk
        }

    /** 包含待定零声母单韵母在内的有效音节列表（用于候选装配与整句上屏）。 */
    val effectivePending: List<FinalHit>
        get() {
            val z = tentativeZeroSyllable ?: return pending
            val hit = FinalHit(
                fin = z,
                finals = listOf(z),
                syllable = z,
                initialPinyin = "",
                initialKey = null,
            )
            val pos = insertAt.coerceIn(0, pending.size)
            return buildList(pending.size + 1) {
                for (i in 0 until pos) add(pending[i])
                add(hit)
                for (i in pos until pending.size) add(pending[i])
            }
        }

    /** 有效音节的拼音列表。 */
    val effectiveSyllables: List<String>
        get() = effectivePending.map { it.syllable ?: "" }

    /** 有效拼音串（含待定零声母单韵母）。 */
    val effectivePinyin: String
        get() = effectiveSyllables.joinToString("")

    /** 把待定零声母单韵母落盘为正式音节（进入笔画辅码等需要实音节的模式前调用）。 */
    fun commitTentativeZero(): Boolean {
        val z = tentativeZeroSyllable ?: return false
        return chooseFinal(z)
    }

    /** 有效整句切分词。 */
    val effectiveSegmentWords: List<String>
        get() = engine.segmentWords(effectiveSyllables)

    /** 有效整句备选切分。 */
    val effectiveAlternativeSentences: List<String>
        get() = engine.segmentSentences(effectiveSyllables)

    /** 有效整串候选词。 */
    val effectivePhraseCandidates: List<String>
        get() = engine.phraseCandidates(effectivePinyin)

    /** 有效整句候选。 */
    val effectiveSentence: String
        get() {
            val syls = effectiveSyllables
            if (syls.isEmpty()) return ""
            val text = engine.segmentWords(syls).joinToString("")
            if (syls.size == 1 && text.length > 1) {
                return engine.candidateCharList(syls[0]).firstOrNull() ?: text
            }
            return text
        }

    /**
     * 预编辑区应显示的内容。
     *
     * 音节还没定下来时显示已输入的编码（如 "b"），
     * 否则用户会以为键盘没反应。
     *
     * 注意：已经完成的音节要一直留在预编辑区里。
     * 敲完 "ni" 再敲下一个音节的第一个键时，这里必须显示 "nih" 而不是 "h"，
     * 否则前面那个音节会在用户眼皮底下消失。
     *
     * 光标在中间时，顺序也按视觉顺序来：
     * `pending[0..insertAt-1]` + 半截音节 + `pending[insertAt..]`。
     */
    val composingText: String
        get() = segments().joinToString("") { it.text }

    /** 预编辑区的一段：完整音节，或「半截音节」（只有声母键）。 */
    private class Segment(
        val hit: FinalHit?,
        val text: String,
        /** 是不是「半截音节」（刚按了声母、韵母还没定）。 */
        val half: Boolean,
        /** 它在 [pending] 里的下标（半截音节没有下标，为 -1）。 */
        val index: Int,
    )

    /**
     * 预编辑区按视觉顺序的分段。
     *
     * 「半截音节」永远排在插入点上——它就是「正在打的那个音节」。
     */
    private fun segments(): List<Segment> {
        val out = ArrayList<Segment>()
        for (i in pending.indices) {
            if (i == insertAt && stage == InputStage.FINAL && firstKey != null) {
                out += Segment(null, halfText(firstKey!!), true, -1)
            }
            out += Segment(pending[i], pending[i].syllable ?: "", false, i)
        }
        if (stage == InputStage.FINAL && insertAt >= pending.size && firstKey != null) {
            out += Segment(null, halfText(firstKey!!), true, -1)
        }
        return out
    }

    /**
     * 半截音节在预编辑区里显示的文字：**声母的拼音**。
     *
     * 显示键位字母是不行的——小鹤里 sh 在 `u` 键上，
     * 屏幕上冒出个 "u" 用户根本看不出那是 "sh"。
     * （单字母声母两者一样，显示的就是那个字母。）
     */
    private fun halfText(key: String): String =
        engine.scheme.initialByKey[key] ?: key

    /**
     * 插入点（下一个音节该插的地方）在预编辑区里的字符偏移。
     *
     * 光标就跟着它走——输入框里看到的插入位置，永远是会话里真正的插入位置。
     */
    private fun insertionOffset(): Int {
        var acc = 0
        val n = insertAt.coerceIn(0, pending.size)
        for (i in 0 until n) acc += pending[i].syllable?.length ?: 0
        // 半截音节就在插入点上，它本身也占位置。
        //
        // ⚠ 要按**显示出来的文字**算，不是按键位字母算：
        // 小鹤里 sh 在 `u` 键上，预编辑区显示的是 "sh"（两个字符），
        // 按键位字母算会少一个——光标就会落在半截音节的中间。
        if (stage == InputStage.FINAL) acc += halfText(firstKey ?: "").length
        return acc
    }

    /** 当前串的默认首字串，用于整句上屏。 */
    val previewChars: String
        get() = pending.joinToString("") {
            engine.candidateCharList(it.syllable ?: "").firstOrNull().orEmpty()
        }

    /** 当前串命中的词（最高频）。 */
    val phrase: String? get() = engine.phraseFor(pinyin)

    /** 当前串命中的全部候选词，按词频降序。 */
    val phraseCandidates: List<String> get() = engine.phraseCandidates(pinyin)

    /** 当前串切分出来的词。 */
    val segmentWords: List<String>
        get() = engine.segmentWords(pending.map { it.syllable ?: "" })

    /**
     * 整句的备选切分（等长候选）。
     *
     * 与 [segmentWords] 的区别：它给的是**前 K 条不同切分**，
     * 每条都是等长整句。既是用户的备选，也是重排模型的候选池。
     */
    val alternativeSentences: List<String>
        get() = engine.segmentSentences(pending.map { it.syllable ?: "" })

    /**
     * 整句候选（分词后拼起来）。
     *
     * **单音节例外**：词库按连写建索引，「西安」（xi'an）的键也是 `xian`，
     * 和单音节 xian 撞在一起。一个音节只对应一个字——单音节输入时
     * 「整句」必须退回该音节的默认首字（先/现/县），
     * 想要「西安」请打两个音节（xi + an）。
     */
    val sentence: String
        get() {
            val text = segmentWords.joinToString("")
            if (pending.size == 1 && text.length > 1) {
                return engine.candidateCharList(pending[0].syllable ?: "")
                    .firstOrNull() ?: text
            }
            return text
        }

    /** 候选字（最后一个音节的）。 */
    val candidates: String
        get() = pending.lastOrNull()?.let { engine.candidateChars(it.syllable ?: "") } ?: ""

    /** 按下一个键。 */
    fun pressKey(key: String): Boolean {
        when (stage) {
            InputStage.INITIAL -> {
                val resolved = engine.resolveFinals(key)
                if (resolved.isEmpty()) return false
                firstKey = key
                finals = resolved
                stage = InputStage.FINAL
                caret = insertionOffset()
                return true
            }

            InputStage.FINAL -> return chooseFinal(key)

            InputStage.SYLLABLE -> {
                // 音节已定，按新字母即开下一个音节
                val resolved = engine.resolveFinals(key)
                if (resolved.isEmpty()) return false
                firstKey = key
                finals = resolved
                stage = InputStage.FINAL
                caret = insertionOffset()
                return true
            }
        }
    }

    /** 当前韵母位是否接受按键 [key]（含零声母全拼第二字母直输）。 */
    fun acceptsFinalKey(key: String): Boolean =
        stage == InputStage.FINAL && engine.resolveFinalHit(firstKey, key, finals) != null

    /** 在韵母位选定一个第二键。 */
    fun chooseFinal(key: String): Boolean {
        val hit = engine.resolveFinalHit(firstKey, key, finals) ?: return false
        // 插在插入点上——光标在中间时，新音节就插在那个位置
        pending.add(insertAt, hit)
        insertAt++
        stage = InputStage.SYLLABLE
        caret = insertionOffset()
        return true
    }

    /**
     * **把光标挪到预编辑区的第 [offset] 个字符处。**
     *
     * 挪完之后，接着按的键会**插在光标处**——
     * 这就是「拼音打错了，点一下就能改」的实现。
     *
     * 光标落在「半截音节」前面时，那半截音节作废（它只占了一个键，
     * 而半截音节只能待在插入点上，没法留在别处）。
     *
     * @return 有没有真的挪动
     */
    fun setCaret(offset: Int): Boolean {
        val text = composingText
        val clamped = offset.coerceIn(0, text.length)
        var acc = 0
        var pendingIdx = 0
        for (s in segments()) {
            if (s.half) {
                if (clamped <= acc) {
                    // 光标在半截音节前面 → 它作废（半截音节只能待在插入点上）
                    firstKey = null
                    finals = emptyMap()
                    stage = if (pending.isNotEmpty()) InputStage.SYLLABLE else InputStage.INITIAL
                }
                // 光标在半截音节后面 → 保留它（下一个键补全它）
                insertAt = pendingIdx
                caret = clamped
                return true
            }
            val segStart = acc
            acc += s.text.length
            pendingIdx++
            if (clamped <= segStart) {
                // 光标在这个音节的开头 → 插在它**前面**
                insertAt = pendingIdx - 1
                caret = clamped
                return true
            }
            if (clamped <= acc) {
                // 光标在这个音节的里面或末尾 → 插在它**后面**
                insertAt = pendingIdx
                caret = clamped
                return true
            }
        }
        insertAt = pendingIdx
        caret = clamped
        return true
    }

    /**
     * **删掉光标前面那个字。**
     *
     * 光标在末尾时，删的是最后一个音节的最后一个字母；
     * 光标在中间时，删的是那一处的字母。
     *
     * 截短之后那个音节可能：
     * - **正好只剩声母**（"ri" → "r"）→ 退回「半截音节」，
     *   用户接着按韵母键就能补上（按 "f" 就是 "ren"）
     * - **还是个体面的音节**（"xian" → "xia"）→ 换成它
     * - **不成立了**（"xian" → "xin"）→ 退而求其次只留光标前面那截，
     *   再不济就把整个音节删掉
     */
    fun deleteBeforeCaret(): Boolean {
        if (caret <= 0) return false
        var acc = 0
        for (s in segments()) {
            if (caret - 1 < acc + s.text.length) {
                val k = (caret - 1) - acc    // 分段内的下标
                return if (s.half) {
                    // 半截音节：整个删掉
                    firstKey = null
                    finals = emptyMap()
                    stage = if (pending.isNotEmpty()) InputStage.SYLLABLE else InputStage.INITIAL
                    caret = acc
                    true
                } else {
                    deleteInSyllable(s.hit!!, k, s.index, acc)
                }
            }
            acc += s.text.length
        }
        return false
    }

    /**
     * 删掉某个音节里的一个字。
     *
     * @param hit   要改的音节
     * @param k     删掉的是它里面的第几个字
     * @param index 它在 pending 里的下标
     * @param segStart 它在预编辑区里的起始偏移
     */
    private fun deleteInSyllable(hit: FinalHit, k: Int, index: Int, segStart: Int): Boolean {
        val orig = hit.syllable ?: ""
        // 删掉第 k 个字：前半截 + 后半截
        val prefix = orig.substring(0, k)
        val suffix = orig.substring(k + 1)
        val cut = prefix + suffix

        // ① 截短之后还是个体面的音节 → 直接换
        //    （最常见："xian" 删掉 "a" → "xin"）
        val cutHit = syllableOf(cut)
        if (cutHit != null) {
            pending[index] = cutHit
            caret = segStart + k
            return true
        }

        val prefixHit = if (prefix.isEmpty()) null else syllableOf(prefix)
        val suffixHit = if (suffix.isEmpty()) null else syllableOf(suffix)

        // ② 前后两截**各自都是音节** → 拆成两个音节
        //
        //    以前只留前半截、后半截直接扔掉——用户删一个字，
        //    结果后面一截拼音凭空消失（用户反馈「删的不是一个字，是别的拼音」）。
        if (prefixHit != null && suffixHit != null) {
            pending[index] = prefixHit
            pending.add(index + 1, suffixHit)
            if (insertAt > index) insertAt++
            caret = segStart + k
            return true
        }

        // ③ 前半截正好只剩声母 → 退回「半截音节」，用户接着按韵母键就能补上
        //    （"ri" 删掉 "i" → "r"，再按 "f" → "ren"）
        //
        //    光标停在**半截音节后面**（segStart + k = 保留部分的长度）：
        //    停在前面的话，下一次退格会越过这个字、删到它前头去
        //    （用户反馈「删除 u 后光标跑到 f 前面，再删就跳过 f 一直往前删」）。
        val initKey = hit.initialKey
        if (prefix.isNotEmpty() && prefix == hit.initialPinyin && initKey != null) {
            pending.removeAt(index)
            insertAt = index
            firstKey = initKey
            finals = engine.resolveFinals(initKey)
            stage = InputStage.FINAL
            caret = segStart + k
            return true
        }

        // ④ 前半截自己是个音节 → 换成它
        //    （后半截不是音节，留不住——但至少只丢它自己那一截）
        if (prefixHit != null) {
            pending[index] = prefixHit
            caret = segStart + k
            return true
        }

        // ⑤ 后半截自己是个音节 → 换成它
        //    （"wei" 删掉 "w" → "ei"；以前整个音节都被删掉了）
        if (suffixHit != null) {
            pending[index] = suffixHit
            caret = segStart + k
            return true
        }

        // ⑥ 整个音节删掉
        pending.removeAt(index)
        if (insertAt > index) insertAt--
        caret = segStart
        return true
    }

    /**
     * 把一段拼音换算成音节；换算不出来（或者换算出来不是它）就 null。
     *
     * 「换算出来不是它」这一条很重要：拼音串被截短之后，
     * 同一个键位编码可能对应另一个音节——那就不是用户想要的那个。
     */
    private fun syllableOf(pinyin: String): FinalHit? {
        if (pinyin.isEmpty()) return null
        // 零声母的音节（a/ai/an/ang/ao/e/ei/en/eng/er/o/ou）走零声母表
        engine.scheme.zeroInitialCodes[pinyin]?.let { code ->
            val hit = hitOf(code, pinyin)
            if (hit != null) return hit
        }
        val code = engine.encode(pinyin)
        if (code.length != 2) return null
        return hitOf(code, pinyin)
    }

    /** 两键编码 → 音节；解出来的音节跟 [expect] 不是同一个就当失败。 */
    private fun hitOf(code: String, expect: String): FinalHit? {
        if (code.length != 2) return null
        val hit = engine.resolveFinals(code.substring(0, 1))[code.substring(1, 2)] ?: return null
        if (hit.syllable != expect) return null
        return hit
    }

    /** 空格上屏：返回要上屏的文本，并清空本轮输入。 */
    fun commitTop(): String? {
        val effPending = effectivePending
        if ((stage != InputStage.SYLLABLE && tentativeZeroSyllable == null) || effPending.isEmpty()) {
            return null
        }
        val effPinyin = effectivePinyin
        // 整串在词库里有命中就优先用它（那是人工标注的词）；
        // 否则用分词拼出来的句子（"woxiangchifan" -> "我想吃饭"）。
        //
        // **单音节只认单字**：词库的 "xian" 命中「西安」是连写造成的，
        // 一个音节上屏只能是一个字（用户反馈）。
        val exact = engine.phraseFor(effPinyin)?.takeIf {
            effPending.size > 1 || it.length == 1
        }
        val segmented = effectiveSentence
        val text = when {
            exact != null && exact.length >= segmented.length -> exact
            segmented.isNotEmpty() -> segmented
            else -> effPending.joinToString("") {
                engine.candidateCharList(it.syllable ?: "").firstOrNull().orEmpty()
            }
        }
        committed += text
        reset()
        return text
    }

    /** 选定一个字上屏：前面的音节用默认首字，最后一个音节用选中的字。 */
    fun commitChar(ch: String): String {
        val base = effectivePending.dropLast(1).joinToString("") {
            engine.candidateCharList(it.syllable ?: "").firstOrNull().orEmpty()
        }
        val text = base + ch
        committed += text
        reset()
        return text
    }

    /** 提交任意文本（候选栏点词时用）。 */
    fun commitText(text: String): String {
        committed += text
        // 整轮提交完了：本轮的累加器作废
        committedSyllables.clear()
        committedText.clear()
        reset()
        return text
    }

    /**
     * **提交前面若干个音节**，剩下的音节**留在会话里继续输入**。
     *
     * ## 为什么需要它
     *
     * 候选栏里既有整句，也有分出来的词。打「cangtianzhijian」时，
     * 候选是「苍天之间 / 苍天 / 之间……」。
     * 用户挑了**前面的**「苍天」——按老逻辑整轮输入就结束了，
     * 后面那半截「zhijian」凭空消失（用户反馈
     * 「在候选区选择前面的文字，后面的文字就会消失」）。
     *
     * 正确的做法是：上屏「苍天」，**「zhijian」留在预编辑区里**，
     * 候选栏接着给「之间」。用户接着按空格就上屏「之间」，
     * 整个过程不需要重新打字。
     *
     * @param text 要上屏的文字
     * @param consumed 这一段文字覆盖了**前面几个音节**
     */
    fun commitPrefix(text: String, consumed: Int): String {
        committed += text
        val tentative = tentativeZeroSyllable
        if (tentative != null) {
            val pos = insertAt.coerceIn(0, pending.size)
            if (consumed > pos) {
                val pendingConsumed = (consumed - 1).coerceIn(0, pending.size)
                for (i in 0 until pos) committedSyllables.add(pending[i].syllable ?: "")
                committedSyllables.add(tentative)
                for (i in pos until pendingConsumed) committedSyllables.add(pending[i].syllable ?: "")
                committedText.append(text)
                if (pendingConsumed > 0) pending.subList(0, pendingConsumed).clear()
                insertAt = 0
                stage = if (pending.isNotEmpty()) InputStage.SYLLABLE else InputStage.INITIAL
                firstKey = null
                finals = emptyMap()
                caret = insertionOffset()
                return text
            }
            if (consumed in 1..pos) {
                committedSyllables.addAll(
                    pending.subList(0, consumed).map { it.syllable ?: "" },
                )
                committedText.append(text)
                pending.subList(0, consumed).clear()
                insertAt = (pos - consumed).coerceIn(0, pending.size)
                caret = insertionOffset()
                return text
            }
        }
        if (consumed > 0 && consumed <= pending.size) {
            // 这一段的音节和文字都记下来——分组选择靠它攒出整句
            committedSyllables.addAll(
                pending.subList(0, consumed).map { it.syllable ?: "" },
            )
            committedText.append(text)
            pending.subList(0, consumed).clear()
            insertAt = (insertAt - consumed).coerceIn(0, pending.size)
        }
        // 剩下的音节还在 → 回到「音节已定」，用户可以接着选词或继续打
        stage = if (pending.isNotEmpty()) InputStage.SYLLABLE else InputStage.INITIAL
        firstKey = null
        finals = emptyMap()
        caret = insertionOffset()
        return text
    }

    /** 退格：音节位回退到韵母位，韵母位回退到声母位，声母位删一个音节，再往后删已上屏字符。 */
    fun backspace(): Boolean {
        when (stage) {
            InputStage.SYLLABLE -> {
                val removed = pending.removeLastOrNull()
                if (insertAt > pending.size) insertAt = pending.size
                // commitPrefix / deleteBeforeCaret 等路径会把 firstKey 清空。
                // 若此时无条件进入 FINAL，keyboard 会因为 finals 为空而全灰按不动。
                if (firstKey == null || finals.isEmpty()) {
                    val initKey = removed?.initialKey
                    val resolved = if (initKey != null) engine.resolveFinals(initKey) else emptyMap()
                    if (initKey != null && resolved.isNotEmpty()) {
                        firstKey = initKey
                        finals = resolved
                        stage = InputStage.FINAL
                    } else {
                        firstKey = null
                        finals = emptyMap()
                        stage = InputStage.INITIAL
                    }
                } else {
                    stage = InputStage.FINAL
                }
                caret = insertionOffset()
                return true
            }

            InputStage.FINAL -> {
                stage = InputStage.INITIAL
                firstKey = null
                finals = emptyMap()
                caret = insertionOffset()
                return true
            }

            InputStage.INITIAL -> {
                // 声母位但还有已完成的音节时，退格应该先把这个音节删掉，
                // 而不是直接去动宿主应用里的已上屏文本——否则会话和宿主会脱节。
                if (pending.isNotEmpty()) {
                    pending.removeLastOrNull()
                    if (insertAt > pending.size) insertAt = pending.size
                    caret = insertionOffset()
                    return true
                }
                if (committed.isEmpty()) return false
                committed = committed.dropLast(1)
                return true
            }
        }
    }

    /** 清空整轮输入。 */
    fun clear() {
        reset()
        committed = ""
        committedSyllables.clear()
        committedText.clear()
    }

    /**
     * 上滑删除：**退一格**。
     *
     * 退的粒度是「**声母/韵母**」，不是整个音节：
     *
     * | 当前状态 | 退一格的结果 |
     * |---|---|
     * | 最后一个是完整音节（"ren"） | 删掉它的**韵母**，退回半截音节（"r"）——用户按个韵母键就能改 |
     * | 最后一个已经是半截音节（"r"） | 整个删掉（没了） |
     * | 拼音全没了 | 返回 null，交给上层去删已上屏的文字 |
     *
     * 为什么不一步删光：用户上滑往往只是想退回一两个音节重打，
     * 一步全删掉等于把已经打对的字也丢了。
     */
    fun swipeDelete(): SwipeRemoval? = when (stage) {
        InputStage.FINAL -> {
            // 半截音节：这一格就是「最后输入的」
            val removal = SwipeRemoval(
                partialFirstKey = firstKey,
                partialFinals = finals,
            )
            firstKey = null
            finals = emptyMap()
            stage = if (pending.isNotEmpty()) InputStage.SYLLABLE else InputStage.INITIAL
            caret = insertionOffset()
            removal
        }

        InputStage.SYLLABLE -> {
            val hit = pending.lastOrNull()
            if (hit == null) {
                null
            } else {
                val initKey = hit.initialKey
                if (initKey != null && hit.initialPinyin.isNotEmpty() && hit.syllable != hit.initialPinyin) {
                    // 有声母 → 删掉韵母，退回半截音节（"ren" → "r"）
                    pending.removeAt(pending.size - 1)
                    if (insertAt > pending.size) insertAt = pending.size
                    firstKey = initKey
                    finals = engine.resolveFinals(initKey)
                    stage = InputStage.FINAL
                    caret = insertionOffset()
                    // 撤销时要把**整个音节**放回去（不是还原成半截）
                    SwipeRemoval(syllable = hit)
                } else {
                    // 零声母音节（ai/e/er…）没有声母可留 → 整个删掉
                    pending.removeAt(pending.size - 1)
                    if (insertAt > pending.size) insertAt = pending.size
                    if (pending.isEmpty()) stage = InputStage.INITIAL
                    caret = insertionOffset()
                    SwipeRemoval(syllable = hit)
                }
            }
        }

        InputStage.INITIAL -> {
            // 理论上 INITIAL 时没有已完成的音节，但退格可能把状态留在这儿
            val hit = pending.removeLastOrNull() ?: return null
            if (insertAt > pending.size) insertAt = pending.size
            caret = insertionOffset()
            SwipeRemoval(syllable = hit)
        }
    }

    /**
     * 整轮输入的状态快照（撤销「全部删掉」时用）。
     */
    fun snapshot(): InputSnapshot = InputSnapshot(
        pending = pending.toList(),
        firstKey = firstKey,
        finals = finals,
        stage = stage,
        insertAt = insertAt,
        caret = caret,
    )

    /**
     * 把整轮输入恢复成快照的样子（撤销「全部删掉」）。
     */
    fun restore(snapshot: InputSnapshot) {
        pending.clear()
        pending.addAll(snapshot.pending)
        firstKey = snapshot.firstKey
        finals = snapshot.finals
        stage = snapshot.stage
        insertAt = snapshot.insertAt
        caret = snapshot.caret
    }

    /**
     * 清空**整轮**输入（不动已上屏的文字）。
     *
     * 「上滑停顿 = 删掉所有已输入的拼音」用这个。
     */
    fun clearInput() {
        pending.clear()
        firstKey = null
        finals = emptyMap()
        stage = InputStage.INITIAL
        insertAt = 0
        caret = 0
    }

    /**
     * 撤销一次上滑删除——把删掉的音节原样放回去。
     */
    fun undoSwipe(removal: SwipeRemoval) {
        removal.syllable?.let {
            pending.add(it)
            if (insertAt > pending.size) insertAt = pending.size
            stage = InputStage.SYLLABLE
            caret = insertionOffset()
        }
        removal.partialFirstKey?.let {
            firstKey = it
            finals = removal.partialFinals
            stage = InputStage.FINAL
            caret = insertionOffset()
        }
    }

    private fun reset() {
        pending.clear()
        stage = InputStage.INITIAL
        firstKey = null
        finals = emptyMap()
        insertAt = 0
        caret = 0
    }
}
