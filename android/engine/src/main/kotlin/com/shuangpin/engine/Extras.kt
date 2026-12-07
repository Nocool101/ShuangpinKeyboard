package com.shuangpin.engine

import java.util.Calendar
import java.util.Locale

/** 附加推荐的类别。 */
enum class ExtraKind {
    /** 表情符号：按上文情绪给两三个。 */
    EMOJI,

    /** 日期：上文在问「今天/明天/几号」时给具体日期。 */
    DATE,

    /** 公式：上文末尾是一个算式时，给出计算结果。 */
    FORMULA,
}

/**
 * 候选栏里的一颗「附加推荐」。
 *
 * 它不是词候选：用户没在打拼音，而是上文需要一点「顺手能上屏」的东西。
 * 点一下就把 [text] 整条上屏。
 */
data class Extra(val text: String, val kind: ExtraKind)

/**
 * **附加推荐**：标点之外，候选栏还能顺手给的那些东西。
 *
 * 任务里写的是「不只推荐文字，还可能推荐标点、Emoji、日期和公式」。
 * 标点在 [Punctuation]（已经上线），这里补齐另外三种。
 *
 * ## 为什么全用本地规则
 *
 * 1. **必须 0 延迟**：这三样都是「看一眼就想点」的东西，
 *    等一次云端往返（1~3 秒）用户早就自己打了。
 * 2. **都有关键线索**：日期看「今天/明天/几号」，公式看末尾的算式，
 *    Emoji 看情绪词——规则表就够，而且**离线可用**。
 * 3. 云端那条路（[LexemePrompts.SYSTEM_NEXT]）偶尔也会给标点，
 *    本地这份是它的兜底，不是竞争关系。
 *
 * ## 什么时候给
 *
 * 只在**没有正在输入的拼音**时给（App 层判断）。
 * 用户正在选字的时候，候选栏每一格都该是字，
 * 插一颗日期进去会让空格键上屏日期而不是选中的词。
 */
object Extras {

    /** 只看上文末尾这么多字——线索都在句尾。 */
    private const val MAX_TAIL = 16

    /**
     * 给出这一轮上文的附加推荐。
     *
     * @param context 已上屏的文本（可以很长，只看末尾）
     * @param now     当前时间（测试注入用；不传就是此刻）
     */
    fun suggest(context: String, now: Calendar = Calendar.getInstance()): List<Extra> {
        val tail = context.takeLast(MAX_TAIL)
        if (tail.isEmpty()) return emptyList()
        val out = ArrayList<Extra>(4)
        date(tail, now)?.let { out += it }
        formula(tail)?.let { out += it }
        out += emoji(tail)
        return out
    }

    // ------------------------------------------------------------------
    // Emoji
    // ------------------------------------------------------------------

    /**
     * 情绪词 → 表情。
     *
     * 只用**两字以上**的词：单字「好」太泛（「你好」不该给 👍），
     * 而且「好」作为语气词几乎每句都有。
     */
    private val EMOJI_RULES: List<Pair<String, List<String>>> = listOf(
        "恭喜" to listOf("🎉", "👏"),
        "太好了" to listOf("🎉", "😄"),
        "真棒" to listOf("👍", "😄"),
        "谢谢" to listOf("🙏"),
        "感谢" to listOf("🙏"),
        "开心" to listOf("😄"),
        "高兴" to listOf("😄"),
        "爱你" to listOf("❤️"),
        "喜欢你" to listOf("❤️"),
        "晚安" to listOf("🌙"),
        "睡觉" to listOf("😴"),
        "加油" to listOf("💪"),
        "辛苦" to listOf("💪"),
        "难过" to listOf("😢"),
        "伤心" to listOf("😢"),
        "遗憾" to listOf("😔"),
        "生气" to listOf("😤"),
        "饿了" to listOf("🍚"),
        "吃饭" to listOf("🍚"),
        "好吃" to listOf("😋"),
        "好累" to listOf("😪"),
        "困了" to listOf("😪"),
        "生日快乐" to listOf("🎂", "🎉"),
        "新年" to listOf("🎊"),
    )

    /** 最多给几个——候选栏每一格都是拇指可点的范围，多了挤掉候选词。 */
    private const val MAX_EMOJI = 2

    private fun emoji(tail: String): List<Extra> {
        val t = trimTailPunct(tail)
        val out = ArrayList<Extra>(MAX_EMOJI)
        for ((word, emojis) in EMOJI_RULES) {
            if (!t.endsWith(word)) continue
            for (e in emojis) {
                if (out.any { it.text == e }) continue
                out += Extra(e, ExtraKind.EMOJI)
                if (out.size >= MAX_EMOJI) return out
            }
        }
        return out
    }

    // ------------------------------------------------------------------
    // 日期
    // ------------------------------------------------------------------

    private const val DATE_TAIL = "，。！？、；：,.!?;: \t\n\r"

    private fun trimTailPunct(s: String): String {
        var t = s
        while (t.isNotEmpty() && t.last() in DATE_TAIL) t = t.dropLast(1)
        return t
    }

    private fun date(tail: String, now: Calendar): Extra? {
        val t = trimTailPunct(tail)
        if (t.isEmpty()) return null

        // 「星期几 / 礼拜几」问的是星期，不是日期
        if (t.endsWith("星期几") || t.endsWith("礼拜几")) {
            val c = copyOf(now)
            return Extra("星期${weekdayName(c)}", ExtraKind.DATE)
        }

        val offset = when {
            t.endsWith("明天") -> 1
            t.endsWith("后天") -> 2
            t.endsWith("昨天") -> -1
            // 「今天」「日期」「几号」都是「把今天的日期给我」
            t.endsWith("今天") || t.endsWith("日期") || t.endsWith("几号") -> 0
            else -> return null
        }
        val c = copyOf(now)
        c.add(Calendar.DAY_OF_MONTH, offset)
        val text = "${c.get(Calendar.MONTH) + 1}月${c.get(Calendar.DAY_OF_MONTH)}日"
        return Extra(text, ExtraKind.DATE)
    }

    private fun copyOf(now: Calendar): Calendar =
        (now.clone() as Calendar).also { it.timeInMillis = now.timeInMillis }

    private fun weekdayName(c: Calendar): String = when (c.get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> "一"
        Calendar.TUESDAY -> "二"
        Calendar.WEDNESDAY -> "三"
        Calendar.THURSDAY -> "四"
        Calendar.FRIDAY -> "五"
        Calendar.SATURDAY -> "六"
        else -> "日"
    }

    // ------------------------------------------------------------------
    // 公式（算术求值）
    // ------------------------------------------------------------------

    /**
     * 末尾的算式。
     *
     * 要求**整段匹配到字符串结尾**：`我算了一下 12*8` 会给结果，
     * `12*8 是多少` 不会（运算符不在末尾，用户还在说别的话）。
     */
    private val FORMULA = Regex("""-?\d+(?:\.\d+)?(?:\s*[-+*/%^]\s*-?\d+(?:\.\d+)?)+""")

    /** 长得像日期的算式（2026-12-07）不当算术——否则会给出 2007。 */
    private val DATE_LIKE = Regex("""\d{4}-\d{1,2}-\d{1,2}""")

    /** 上文在说日期时，纯减号算式不当算术（「今天 12-07」不是 5）。 */
    private val DATE_WORDS = listOf("今天", "明天", "后天", "昨天", "日期", "几号", "星期", "号")

    private fun formula(tail: String): Extra? {
        val m = FORMULA.find(tail) ?: return null
        if (m.range.last != tail.length - 1) return null
        // 前面紧挨着字母/数字时不当算式：`abc12+3` 里的 `12+3` 不是用户的意思。
        // 注意**不能**用 isLetterOrDigit：汉字也算 letter，
        // 「我算12+3」会被误伤。
        if (m.range.first > 0) {
            val prev = tail[m.range.first - 1]
            if (prev in 'a'..'z' || prev in 'A'..'Z' || prev.isDigit()) return null
        }
        val expr = m.value.replace(" ", "")
        if (DATE_LIKE.matches(expr)) return null
        // 「今天 12-07」这种：上文在说日期，纯减号不当算术（否则会给 5）
        if (expr.contains('-') && !expr.contains('+') && !expr.contains('*') &&
            !expr.contains('/') && !expr.contains('%') && !expr.contains('^') &&
            DATE_WORDS.any { tail.contains(it) }
        ) return null
        val v = Arith(expr).evaluate() ?: return null
        if (!v.isFinite()) return null
        val text = format(v)
        if (text.isEmpty()) return null
        return Extra("= $text", ExtraKind.FORMULA)
    }

    /** 结果格式：整数不带小数点，小数最多 6 位并去掉尾零。 */
    internal fun format(v: Double): String {
        if (v == Math.floor(v) && Math.abs(v) < 1e15) {
            return v.toLong().toString()
        }
        return String.format(Locale.US, "%.6f", v)
            .trimEnd('0')
            .trimEnd('.')
    }

    /**
     * 极简算术求值器。
     *
     * 不用 `eval`（JVM 上没有），也不用脚本引擎——那会把依赖和执行风险带进来。
     * 文法就下面这几条，递归下降，`^` 右结合：
     *
     * ```
     * expr  := term (('+'|'-') term)*
     * term  := power (('*'|'/'|'%') power)*
     * power := unary ('^' power)?
     * unary := ('+'|'-') unary | number
     * ```
     *
     * 除零 / 非法字符 / 没除尽 → null（**不给结果比给错结果好**）。
     */
    private class Arith(private val s: String) {
        private var i = 0

        fun evaluate(): Double? {
            val v = expr() ?: return null
            return if (i == s.length) v else null
        }

        private fun expr(): Double? {
            var v = term() ?: return null
            while (i < s.length && (s[i] == '+' || s[i] == '-')) {
                val op = s[i++]
                val r = term() ?: return null
                v = if (op == '+') v + r else v - r
            }
            return v
        }

        private fun term(): Double? {
            var v = power() ?: return null
            while (i < s.length && (s[i] == '*' || s[i] == '/' || s[i] == '%')) {
                val op = s[i++]
                val r = power() ?: return null
                v = when (op) {
                    '*' -> v * r
                    '/' -> if (r == 0.0) return null else v / r
                    else -> if (r == 0.0) return null else v % r
                }
            }
            return v
        }

        private fun power(): Double? {
            val base = unary() ?: return null
            if (i < s.length && s[i] == '^') {
                i++
                val exp = power() ?: return null
                return Math.pow(base, exp)
            }
            return base
        }

        private fun unary(): Double? {
            if (i >= s.length) return null
            return when (s[i]) {
                '+' -> {
                    i++
                    unary()
                }
                '-' -> {
                    i++
                    unary()?.let { -it }
                }
                else -> number()
            }
        }

        private fun number(): Double? {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i == start) return null
            return s.substring(start, i).toDoubleOrNull()
        }
    }
}
