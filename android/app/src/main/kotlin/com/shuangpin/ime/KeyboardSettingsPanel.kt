package com.shuangpin.ime

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/**
 * 键盘上的「**设置**」浮层。
 *
 * 入口是键盘顶部那颗 **⚙ 设置键**——
 * 它在**候选区左边**，单手模式下正好**正对常用标点竖列的顶端**
 * （跟系统输入法把工具键放在那一列上面是一个道理）。
 *
 * 之前改键盘设置只有「系统设置 → 语言和输入法 → 键盘 → 设置」那条很深的路，
 * 十个人九个找不到；现在在键盘上点一下就能改。
 *
 * 这一屏能改两件事：
 *
 * | 分区 | 能改什么 |
 * |---|---|
 * | **键盘布局** | 全键盘 / 单手·右手 / 单手·左手，以及韵母位的排法 |
 * | **键盘大小** | 高度、宽度都能自由拖（单手模式才有用宽度） |
 *
 * 跟系统输入法的「键盘调节」是一个意思：改完**立刻生效**，不用重启输入法。
 */
class KeyboardSettingsPanel(context: Context) : FrameLayout(context) {

    interface Listener {
        /** 选了新的键盘形态（`full` / `right` / `left`）。 */
        fun onLayoutChoice(value: String)

        /** 选了新的韵母位排法（`fixed` / `thumb` / `hide`）。 */
        fun onFinalArrangeChoice(value: String)

        /** 键盘高度倍数变了（1.0 = 标准高度）。 */
        fun onHeightScale(scale: Float)

        /** 单手模式键盘宽度比例变了（0.8 = 标准宽度）。 */
        fun onWidthRatio(ratio: Float)

        /** 「重置」：全部回到默认值。 */
        fun onReset()

        /** 关掉这一屏。 */
        fun onClose()
    }

    var listener: Listener? = null

    // ---- 当前值（弹出来的时候按设置填进去）----

    private var layoutValue: String = ImeSettings.KEY_LAYOUT_RIGHT
    private var finalValue: String = ImeSettings.FINAL_ARRANGE_FIXED
    private var heightScale: Float = ImeSettings.DEFAULT_KB_HEIGHT_SCALE
    private var widthRatio: Float = ImeSettings.DEFAULT_KB_WIDTH_RATIO

    /** 当前是横屏还是竖屏：高度/宽度的范围、默认值、存哪一条都按它分。 */
    private var landscape: Boolean = false

    var palette: ImePalette = ImeTheme.palette(context)
        set(value) {
            if (field != value) {
                field = value
                applyPalette()
            }
        }

    private val layoutChips = mutableMapOf<String, TextView>()
    private val finalChips = mutableMapOf<String, TextView>()
    private val inkLabels = mutableListOf<TextView>()
    private val mutedLabels = mutableListOf<TextView>()
    private lateinit var cardBox: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var closeBtn: TextView
    private lateinit var resetBtn: TextView
    private lateinit var doneBtn: TextView
    private lateinit var heightValue: TextView
    private lateinit var widthValue: TextView
    private lateinit var heightBar: SeekBar
    private lateinit var widthBar: SeekBar
    private lateinit var dirHint: TextView

    init {
        // 半透明遮罩：把底下的键盘压暗，这一屏才浮得起来。
        setBackgroundColor(0xB3000000.toInt())
        // 遮罩必须吃掉点击——不然用户调设置的时候，按到的是底下的键盘键。
        isClickable = true
        setOnClickListener { /* 吃掉 */ }

        val scroll = ScrollView(context).apply {
            // 面板比键盘高的时候能滚，不至于把「重置/完成」挤出屏幕。
            // ⚠ **不要 fillViewport**：那会把卡片拉成跟键盘一样高，
            // 白底铺满整个键盘，看着像键盘变成一张白纸。
            isFillViewport = false
            clipToPadding = false
        }
        val card = buildCard()
        scroll.addView(
            card,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ).also {
                it.leftMargin = dp(8f).toInt()
                it.rightMargin = dp(8f).toInt()
                it.topMargin = dp(3f).toInt()
            },
        )
        addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    /**
     * 按当前设置刷新这一屏（弹出来的时候调一次）。
     *
     * 滑杆的位置也跟着设置走——上次调到 60% 的高度，这次打开还是 60%。
     */
    fun bind(
        layout: String,
        finalArrange: String,
        height: Float,
        width: Float,
        landscape: Boolean,
    ) {
        this.landscape = landscape
        layoutValue = layout
        finalValue = finalArrange
        heightScale = height.coerceIn(minHeight(), ImeSettings.MAX_KB_HEIGHT_SCALE)
        widthRatio = width.coerceIn(ImeSettings.MIN_KB_WIDTH_RATIO, ImeSettings.MAX_KB_WIDTH_RATIO)
        // 横屏、竖屏两套尺寸：滑杆的起点/范围也得跟着换，
        // 不然横屏调到 70% 在竖屏的滑杆上看起来像“被偷偷改过”。
        heightBar.max = heightBarMax()
        heightBar.progress = heightPct(heightScale)
        widthBar.progress = widthPct(widthRatio)
        heightValue.text = "${(heightScale * 100).toInt()}%"
        widthValue.text = "${(widthRatio * 100).toInt()}%"
        dirHint.text = if (landscape) {
            "当前横屏：高度/宽度跟竖屏分开存"
        } else {
            "当前竖屏：高度/宽度跟横屏分开存"
        }
        refreshChips()
    }

    // ------------------------------------------------------------------
    // 界面
    // ------------------------------------------------------------------

    private fun buildCard(): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f).toInt(), dp(6f).toInt(), dp(12f).toInt(), dp(6f).toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(14f)
                setColor(palette.cardSurface)
            }
        }
        cardBox = box

        // ---- 标题行 ----
        val title = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleText = TextView(context).apply {
            text = "键盘设置"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.ink)
        }
        title.addView(
            titleText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        closeBtn = TextView(context).apply {
            text = "✕"
            textSize = 17f
            setTextColor(palette.muted)
            gravity = Gravity.CENTER
            contentDescription = "关闭"
            setOnClickListener { listener?.onClose() }
        }
        title.addView(
            closeBtn,
            LinearLayout.LayoutParams(dp(30f).toInt(), dp(26f).toInt()),
        )
        box.addView(title)

        // ---- 左右两栏 ----
        //
        // ⚠ **必须压进键盘那一块高度里**（216 dp）：
        // 面板是浮在键盘上面的，超出部分会被屏幕底边切掉——
        // 滑杆和「完成」按钮是最不能被切的东西。
        // 所以左边放「布局」那几颗按钮，右边放「大小」两根滑杆。
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }

        // ---- 左栏：键盘布局 ----
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        left.addView(sectionLabel("键盘布局"))
        val layoutOptions = listOf(
            "全键盘" to ImeSettings.KEY_LAYOUT_FULL,
            "单手·右手" to ImeSettings.KEY_LAYOUT_RIGHT,
            "单手·左手" to ImeSettings.KEY_LAYOUT_LEFT,
        )
        addChipGrid(left, layoutOptions, layoutChips) { value ->
            layoutValue = value
            refreshChips()
            listener?.onLayoutChoice(value)
        }

        // ---- 左栏：韵母位排法 ----
        left.addView(sectionLabel("韵母位排法"))
        val finalOptions = listOf(
            "固定小鹤" to ImeSettings.FINAL_ARRANGE_FIXED,
            "拇指优先" to ImeSettings.FINAL_ARRANGE_THUMB,
            "不显韵母" to ImeSettings.FINAL_ARRANGE_HIDE,
        )
        addChipGrid(left, finalOptions, finalChips) { value ->
            finalValue = value
            refreshChips()
            listener?.onFinalArrangeChoice(value)
        }

        body.addView(
            left,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f),
        )

        // ---- 右栏：键盘大小 ----
        val right = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f).toInt(), 0, 0, 0)
        }
        right.addView(sectionLabel("键盘大小"))
        dirHint = TextView(context).apply {
            textSize = 11f
            setTextColor(palette.muted)
            setPadding(0, 0, 0, dp(2f).toInt())
        }
        mutedLabels += dirHint
        right.addView(dirHint)

        heightValue = TextView(context).apply {
            textSize = 12f
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setTextColor(palette.muted)
        }
        mutedLabels += heightValue
        heightBar = makeSeekBar(
            max = heightBarMax(),
        ) { pct ->
            val scale = minHeight() + pct / 100f
            heightScale = scale
            heightValue.text = "${(scale * 100).toInt()}%"
            listener?.onHeightScale(scale)
        }
        right.addView(sliderRow("高度", heightBar, heightValue))

        widthValue = TextView(context).apply {
            textSize = 12f
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setTextColor(palette.muted)
        }
        mutedLabels += widthValue
        widthBar = makeSeekBar(
            max = ((ImeSettings.MAX_KB_WIDTH_RATIO - ImeSettings.MIN_KB_WIDTH_RATIO) * 100).toInt(),
        ) { pct ->
            val ratio = ImeSettings.MIN_KB_WIDTH_RATIO + pct / 100f
            widthRatio = ratio
            widthValue.text = "${(ratio * 100).toInt()}%"
            listener?.onWidthRatio(ratio)
        }
        right.addView(sliderRow("宽度", widthBar, widthValue))

        // ---- 右栏：重置 / 完成 ----
        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        resetBtn = makeButton("重置") {
            layoutValue = ImeSettings.KEY_LAYOUT_RIGHT
            finalValue = ImeSettings.FINAL_ARRANGE_FIXED
            // “重置”只重置**当前方向**那一套——
            // 把横屏调好的高度顺手清掉不是用户想要的。
            heightScale = ImeSettings.defaultKbHeightScale(landscape)
            widthRatio = ImeSettings.DEFAULT_KB_WIDTH_RATIO
            heightBar.max = heightBarMax()
            heightBar.progress = heightPct(heightScale)
            widthBar.progress = widthPct(widthRatio)
            heightValue.text = "${(heightScale * 100).toInt()}%"
            widthValue.text = "${(widthRatio * 100).toInt()}%"
            refreshChips()
            listener?.onReset()
        }
        bottom.addView(
            resetBtn,
            LinearLayout.LayoutParams(0, dp(34f).toInt(), 1f),
        )
        doneBtn = makeButton("完成", primary = true) { listener?.onClose() }
        bottom.addView(
            doneBtn,
            LinearLayout.LayoutParams(0, dp(34f).toInt(), 1f).also {
                it.leftMargin = dp(8f).toInt()
            },
        )
        right.addView(
            bottom,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(6f).toInt() },
        )

        body.addView(
            right,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        box.addView(body)

        return box
    }

    private fun sectionLabel(text: String): View = TextView(context).apply {
        this.text = text
        textSize = 12f
        setTextColor(palette.muted)
        setPadding(0, dp(4f).toInt(), 0, dp(2f).toInt())
        mutedLabels += this
    }

    /**
     * 一项滑杆：**上面一行是小标签 + 数值，下面是滑杆**。
     *
     * 滑杆单独占一行才拖得动——挤在标签右边那一行里，
     * 手指想拖滑块很容易按到旁边的标签上。
     */
    private fun sliderRow(label: String, bar: SeekBar, value: View): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val labelView = TextView(context).apply {
            text = label
            textSize = 13f
            setTextColor(palette.ink)
        }
        inkLabels += labelView
        head.addView(
            labelView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        head.addView(
            value,
            LinearLayout.LayoutParams(dp(42f).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        col.addView(head)
        col.addView(
            bar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(24f).toInt(),
            ),
        )
        return col
    }

    private fun makeSeekBar(max: Int, onChange: (Int) -> Unit): SeekBar = SeekBar(context).apply {
        this.max = max
        // 系统默认的滑杆左右留白太宽，实际能拖的轨道就剩一小截。
        val pad = dp(2f).toInt()
        setPadding(pad, 0, pad, 0)
        progressTintList = ColorStateList.valueOf(palette.accent)
        thumbTintList = ColorStateList.valueOf(palette.accent)
        progressBackgroundTintList = ColorStateList.valueOf(palette.sliderTrack)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                onChange(progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}

            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun addChipGrid(
        parent: LinearLayout,
        options: List<Pair<String, String>>,
        chipMap: MutableMap<String, TextView>,
        onSelect: (String) -> Unit,
    ) {
        // 一行放两颗，超过自动换行；避免挤在同一行里文字换行撑高面板
        options.chunked(2).forEachIndexed { rowIdx, chunk ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for ((label, value) in chunk) {
                val chip = makeChip(label) { onSelect(value) }
                chipMap[value] = chip
                row.addView(chip)
            }
            parent.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also {
                    if (rowIdx > 0) it.topMargin = dp(4f).toInt()
                },
            )
        }
    }

    private fun makeChip(text: String, onClick: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        includeFontPadding = false
        // ⚠ **必须单行**：列宽有限，文字一换行芯片就变成两行高，
        // 整个面板就被撑出屏幕底边了。
        isSingleLine = true
        setTextColor(palette.ink)
        setPadding(dp(9f).toInt(), dp(5f).toInt(), dp(9f).toInt(), dp(5f).toInt())
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.rightMargin = dp(6f).toInt() }
        setOnClickListener { onClick() }
    }

    private fun makeButton(text: String, primary: Boolean = false, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(if (primary) Color.WHITE else palette.ink)
            background = GradientDrawable().apply {
                cornerRadius = dp(9f)
                setColor(if (primary) palette.accent else palette.chipNeutralBg)
            }
            setOnClickListener { onClick() }
        }

    private fun applyPalette() {
        cardBox.background = GradientDrawable().apply {
            cornerRadius = dp(14f)
            setColor(palette.cardSurface)
        }
        titleText.setTextColor(palette.ink)
        closeBtn.setTextColor(palette.muted)
        for (tv in inkLabels) tv.setTextColor(palette.ink)
        for (tv in mutedLabels) tv.setTextColor(palette.muted)
        heightBar.progressTintList = ColorStateList.valueOf(palette.accent)
        heightBar.thumbTintList = ColorStateList.valueOf(palette.accent)
        heightBar.progressBackgroundTintList = ColorStateList.valueOf(palette.sliderTrack)
        widthBar.progressTintList = ColorStateList.valueOf(palette.accent)
        widthBar.thumbTintList = ColorStateList.valueOf(palette.accent)
        widthBar.progressBackgroundTintList = ColorStateList.valueOf(palette.sliderTrack)
        resetBtn.setTextColor(palette.ink)
        resetBtn.background = GradientDrawable().apply {
            cornerRadius = dp(9f)
            setColor(palette.chipNeutralBg)
        }
        doneBtn.setTextColor(Color.WHITE)
        doneBtn.background = GradientDrawable().apply {
            cornerRadius = dp(9f)
            setColor(palette.accent)
        }
        refreshChips()
    }

    /** 把「选中的」那几颗点成蓝底白字，其余是灰底黑字。 */
    private fun refreshChips() {
        refreshChipGroup(layoutChips, layoutValue)
        refreshChipGroup(finalChips, finalValue)
    }

    private fun refreshChipGroup(chips: Map<String, TextView>, selected: String) {
        for ((value, chip) in chips) {
            val on = value == selected
            chip.setTextColor(if (on) Color.WHITE else palette.ink)
            chip.background = GradientDrawable().apply {
                cornerRadius = dp(8f)
                setColor(if (on) palette.accent else palette.chipNeutralBg)
            }
        }
    }

    // ------------------------------------------------------------------

    /** 当前方向的高度下限（横屏更低：屏幕就那么高）。 */
    private fun minHeight(): Float = ImeSettings.minKbHeightScale(landscape)

    private fun heightBarMax(): Int =
        ((ImeSettings.MAX_KB_HEIGHT_SCALE - minHeight()) * 100).toInt()

    private fun heightPct(scale: Float): Int =
        ((scale - minHeight()) * 100).toInt()

    private fun widthPct(ratio: Float): Int =
        ((ratio - ImeSettings.MIN_KB_WIDTH_RATIO) * 100).toInt()

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
