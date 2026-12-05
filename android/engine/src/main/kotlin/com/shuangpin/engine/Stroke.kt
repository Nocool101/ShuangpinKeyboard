package com.shuangpin.engine

/**
 * **小鹤形码（笔画）**：按字的「第一笔 + 最后一笔」来挑字。
 *
 * 双拼同音字多，「sheng」有生、声、圣、胜、升…… 光靠词频，常用字也常要翻页。
 * 形码给的是**字形**这条第二线索：
 *
 * ```
 *   生 = 丿 ... 一  → 输入「丿」+「一」出字
 *   口 = 丨 ... 一
 *   卓 = 丨 ... 丨
 * ```
 *
 * 用户点候选栏右侧的「辅码」键 → 键盘切成笔画键盘（一丨丿丶乙），
 * 按第一笔、最后一笔，候选就只剩首末笔对得上的字。
 *
 * ## 数据
 *
 * `ime/strokes.txt`（`tools/gen_strokes.py` 从 makemeahanzi 笔顺数据生成）：
 * 每个字首笔、末笔各一个字符。字形分类只有五种：
 * 一（横）、丨（竖）、丿（撇）、丶（点/捺）、乙（折）。
 *
 * ## 为什么只要首末两笔
 *
 * 小鹤形码的「音托形」思路就是**用最少的形码信息**把同音字分下去：
 * 首笔决定字的上/左起手，末笔决定收笔，两个字通常就够把常用字分到个位数。
 * 打全笔顺对输入速度的伤害远大于收益。
 */
class StrokeTable(private val entries: Map<String, Entry>) {

    /** 一个字的笔形。 */
    class Entry(
        val first: Char,
        val last: Char,
        /** 完整笔形序列（用于「用户笔顺跟标准不一样」时的宽松匹配）。 */
        val sequence: String,
    )

    private fun entryOf(ch: Char): Entry? = entries[ch.toString()]

    fun firstOf(ch: Char): Char? = entryOf(ch)?.first

    fun lastOf(ch: Char): Char? = entryOf(ch)?.last

    /**
     * 过滤候选字——**分档匹配**。
     *
     * 用户的笔顺习惯不统一（「颖」有人先写竖弯钩，「及」有人先写折），
     * 只认标准首末的话这些字就永远打不出来。所以按四档：
     *
     * | 档 | 条件 | 排序 |
     * |---|---|---|
     * | ① 严格 | 首笔 == 第1笔，末笔 == 第2笔 | 词频 |
     * | ② 互换 | 首末对调（用户先写末笔） | 词频 |
     * | ③ 宽松 | 两笔都出现在该字的笔形序列里 | 越靠近首/末越前 |
     *
     * 只输入一笔时：首/末命中 → ①档，出现在字中间 → ③档。
     *
     * 宽松档的「靠近首/末」用位置分：`首笔位置 + (末笔位置离末尾的距离)`，
     * 分数越小越像标准首末笔——同一档里先把最像标准笔顺的字给用户。
     */
    fun filter(
        chars: List<String>,
        typed: String,
        /** 用户自己的笔顺习惯：这些字直接提到最前面。 */
        preferred: Set<String> = emptySet(),
    ): List<String> {
        if (typed.isEmpty()) return chars
        val a = typed[0]
        val b = typed.getOrNull(1)
        val strict = ArrayList<String>(chars.size)
        val swapped = ArrayList<String>(chars.size)
        val loose = ArrayList<Pair<Int, String>>(chars.size)
        for (word in chars) {
            val e = entryOf(word.first()) ?: continue
            if (b == null) {
                if (e.first == a || e.last == a) {
                    strict += word
                } else {
                    val pos = e.sequence.indexOf(a)
                    if (pos >= 0) loose += closeness(pos, e.sequence.length) to word
                }
            } else {
                if (e.first == a && e.last == b) {
                    strict += word
                } else if (e.first == b && e.last == a) {
                    swapped += word
                } else {
                    val pa = e.sequence.indexOf(a)
                    val pb = e.sequence.lastIndexOf(b)
                    // a、b 得是**两笔**（同一位置不能算两笔）；
                    // 用户按了两下同一笔（例如「丨丨」）时允许首/末各一处
                    if (pa >= 0 && pb >= 0 && (a != b || pa != pb)) {
                        val score = pa + (e.sequence.length - 1 - pb)
                        loose += score to word
                    }
                }
            }
        }
        // sortedBy 是稳定排序：同分时保持词频顺序
        val ranked = strict + swapped + loose.sortedBy { it.first }.map { it.second }
        if (preferred.isEmpty()) return ranked
        // **用户习惯优先**：学过的字跨档提到最前。
        // 用户明确点过「这个拼音 + 这两笔 = 这个字」，比标准笔顺更贴近他本人。
        val head = ranked.filter { it in preferred }
        if (head.isEmpty()) return ranked
        return head + ranked.filterNot { it in preferred }
    }

    /** 一个位置离「首笔 / 末笔」有多近（0 = 就是首/末笔）。 */
    private fun closeness(pos: Int, length: Int): Int =
        minOf(pos, length - 1 - pos)

    /** 这个字是否匹配（当前输入）。 */
    fun matches(ch: Char, typed: String): Boolean {
        if (typed.isEmpty()) return true
        val e = entryOf(ch) ?: return false
        val first = typed[0]
        val last = if (typed.length >= 2) typed[1] else null
        return e.first == first && (last == null || e.last == last)
    }
}

/** 笔画表的解析。 */
object StrokeData {

    /** 笔画键的五个字符（键盘上显示的就是它们）。 */
    const val HENG = '一'
    const val SHU = '丨'
    const val PIE = '丿'
    const val DIAN = '丶'
    const val ZHE = '乙'

    /** 五个合法笔画字符。 */
    val STROKES = listOf(HENG, SHU, PIE, DIAN, ZHE)

    fun isStroke(text: String): Boolean =
        text.length == 1 && text[0] in STROKES

    /**
     * 行格式：`字<TAB>首笔<TAB>末笔`
     */
    fun parse(lines: List<String>): StrokeTable {
        val map = HashMap<String, StrokeTable.Entry>(lines.size * 2)
        for (line in lines) {
            if (line.startsWith("#")) continue
            val cols = line.split('\t')
            if (cols.size < 3) continue
            val ch = cols[0]
            if (ch.length != 1) continue
            val first = cols[1].trim()
            val last = cols[2].trim()
            if (first.length != 1 || last.length != 1) continue
            // 第 4 列是完整笔形序列；老格式只有三列时退化成「首 + 末」
            val seq = cols.getOrNull(3)?.trim().orEmpty().ifEmpty { first + last }
            map[ch] = StrokeTable.Entry(first[0], last[0], seq)
        }
        return StrokeTable(map)
    }

    /** 空表：数据还没加载时用（空输入等于不过滤）。 */
    fun empty(): StrokeTable = StrokeTable(emptyMap())
}
