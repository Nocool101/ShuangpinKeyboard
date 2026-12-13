package com.shuangpin.ime

import android.content.Context
import android.content.SharedPreferences
import com.shuangpin.engine.AsrProtocol

/**
 * 输入法的全部设置。
 *
 * 集中在一处的原因：**设置界面、输入法服务、语音控制器读的是同一份**。
 * 散在各处的 prefs 迟早会写出「设置页改了没生效」这种 bug。
 *
 * 配置分四组：
 * - **云端大模型**（联想 / 消歧 / 纠错都用它）：开关、协议、端点、模型名、key
 * - **端侧重排**：开关
 * - **语音输入**：开关、ASR 端点、模型名、key、语言
 * - **自动纠错**：开关、提示还是直接改
 */
class ImeSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 搬家的时候要读老配置，得留个 Context。 */
    private val appContext: Context = context.applicationContext

    init {
        migrateLegacy()
    }

    // ------------------------------------------------------------------
    // 云端大模型
    // ------------------------------------------------------------------

    /** 云端功能总开关（联想 / 消歧 / 纠错都归它管）。 */
    var llmEnabled: Boolean
        get() = prefs.getBoolean(KEY_LLM_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_LLM_ENABLED, v).apply()

    /**
     * 协议：
     * - `auto`（默认）：**自动识别**——地址含 `/anthropic` `/api/plan` `/v1/messages`
     *   走 Anthropic 兼容；`http://…`（自建/局域网）走自建服务；其余走 OpenAI 兼容。
     *   识别错了会自动换另一种协议重试一次（见 `LexemeClient.doAuto`）。
     * - `service`：自建服务（`tools/lexeme_server.mjs`），**key 留在服务端**
     * - `openai`：OpenAI 兼容（任意厂商，地址填 base），key 存在本机
     * - `anthropic`：Anthropic 兼容（任意厂商，地址填 base），key 存在本机
     */
    var llmProtocol: String
        get() = prefs.getString(KEY_LLM_PROTOCOL, PROTOCOL_AUTO) ?: PROTOCOL_AUTO
        set(v) = prefs.edit().putString(KEY_LLM_PROTOCOL, v).apply()

    /** 服务地址。自建服务填 `http://192.168.x.x:8787`；直连填 API base（如 `https://api.x.com/v1`）。 */
    var llmEndpoint: String
        get() = prefs.getString(KEY_LLM_ENDPOINT, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LLM_ENDPOINT, v.trim()).apply()

    /** 模型名。空 = 用服务端自己配的那个。 */
    var llmModel: String
        get() = prefs.getString(KEY_LLM_MODEL, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LLM_MODEL, v.trim()).apply()

    /** API Key。**OpenAI / Anthropic 兼容时填**；走自建服务时留在服务端，这里不用填。 */
    var llmApiKey: String
        get() = prefs.getString(KEY_LLM_API_KEY, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LLM_API_KEY, v.trim()).apply()

    /** 采样温度。 */
    var llmTemperature: Float
        get() = prefs.getString(KEY_LLM_TEMPERATURE, "0.3")?.toFloatOrNull() ?: 0.3f
        set(v) = prefs.edit().putString(KEY_LLM_TEMPERATURE, v.toString()).apply()

    /**
     * **超级联想**：刚打完一个问句时，让云端给一条能直接上屏的简短答案。
     *
     * 默认开。只在「明显是问句」时发请求（句末问号 / 句尾带疑问词），
     * 不是每句话都问；关掉之后完全不发这一类请求。
     */
    var superSuggestEnabled: Boolean
        get() = prefs.getBoolean(KEY_SUPER_SUGGEST, true)
        set(v) = prefs.edit().putBoolean(KEY_SUPER_SUGGEST, v).apply()

    /**
     * **语音智能整理**：转写完之后让大模型去口水词、合并重复、处理改口、补标点。
     *
     * 默认开。原文**先上屏**，整理结果到了再替换（最多 10 秒窗口）；
     * 拿不到就保留原文，不会阻塞出字。
     */
    var voicePolishEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOICE_POLISH, true)
        set(v) = prefs.edit().putBoolean(KEY_VOICE_POLISH, v).apply()

    /**
     * 主题模式：
     * - `auto`（默认）：跟随手机系统的浅色 / 深色模式自动切换
     * - `light`：固定亮色主题
     * - `dark`：固定暗色主题
     */
    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, THEME_AUTO) ?: THEME_AUTO
        set(v) = prefs.edit().putString(KEY_THEME_MODE, v).apply()

    /**
     * 键盘形态：
     * - `full`：全键盘，横跨屏宽
     * - `right`：单手·右手，字母区收窄到右侧
     * - `left`：单手·左手，字母区收窄到左侧
     *
     * **默认单手右手**——单手模式是这套键盘的推荐用法。
     * 字母的相对位置三种形态都一样（双拼的位置记忆不能动）。
     */
    var keyLayout: String
        get() = prefs.getString(KEY_KEY_LAYOUT, KEY_LAYOUT_RIGHT) ?: KEY_LAYOUT_RIGHT
        set(v) = prefs.edit().putString(KEY_KEY_LAYOUT, v).apply()

    /**
     * 韵母位的排法：
     * - `fixed`（默认）：**小鹤双拼标准布局**——每个韵母永远在它那个键上
     * - `thumb`：单手模式下把韵母聚到拇指那一侧（按常用度重排）
     * - `hide`：按完声母后不再切换显示韵母（保持声母位键面，适合盲打提速）
     *
     * 默认选 `fixed`：用户反馈「目前的布局不容易记忆」。
     * 重排过的那套每换一个声母就要重新认一遍键位，
     * 固定之后肌肉记忆才立得住（ao 永远在 c、ian 永远在 m……）。
     */
    var finalArrange: String
        get() = prefs.getString(KEY_FINAL_ARRANGE, FINAL_ARRANGE_FIXED) ?: FINAL_ARRANGE_FIXED
        set(v) = prefs.edit().putString(KEY_FINAL_ARRANGE, v).apply()

    /**
     * **键盘高度**的倍数（1.0 = 标准 216 dp）——**横屏、竖屏各存一份**。
     *
     * 横屏时屏幕高度只有竖屏的三分之二左右，沿用竖屏调好的高度会盖掉小半个屏幕。
     * 所以两份配置分开存、分开生效：转一次屏就换一套尺寸，互不污染。
     *
     * 在键盘上的「设置」面板里调，调完立刻生效。
     */
    fun kbHeightScale(landscape: Boolean): Float =
        prefs.getFloat(
            if (landscape) KEY_KB_HEIGHT_SCALE_LAND else KEY_KB_HEIGHT_SCALE,
            if (landscape) DEFAULT_KB_HEIGHT_SCALE_LAND else DEFAULT_KB_HEIGHT_SCALE,
        )

    /** 写当前方向的键盘高度倍数（越界自动夹紧，横屏下限更低）。 */
    fun setKbHeightScale(scale: Float, landscape: Boolean) = prefs.edit()
        .putFloat(
            if (landscape) KEY_KB_HEIGHT_SCALE_LAND else KEY_KB_HEIGHT_SCALE,
            scale.coerceIn(minKbHeightScale(landscape), MAX_KB_HEIGHT_SCALE),
        )
        .apply()

    /**
     * **单手模式下键盘本体占屏宽的比例**（0.80 = 标准）——同样横竖屏各存一份。
     *
     * 只在单手模式（全键盘 / 单手右手 / 单手左手）有意义：
     * 全键盘模式下键盘横跨整个屏宽，这个值不参与计算。
     */
    fun kbWidthRatio(landscape: Boolean): Float =
        prefs.getFloat(
            if (landscape) KEY_KB_WIDTH_RATIO_LAND else KEY_KB_WIDTH_RATIO,
            DEFAULT_KB_WIDTH_RATIO,
        )

    /** 写当前方向的单手键盘宽度比例。 */
    fun setKbWidthRatio(ratio: Float, landscape: Boolean) = prefs.edit()
        .putFloat(
            if (landscape) KEY_KB_WIDTH_RATIO_LAND else KEY_KB_WIDTH_RATIO,
            ratio.coerceIn(MIN_KB_WIDTH_RATIO, MAX_KB_WIDTH_RATIO),
        )
        .apply()

    /**
     * **悬浮键盘位置**（横屏）：0~1 的相对坐标（0 = 靠左/上，1 = 靠右/下）。
     *
     * 存比例而不是像素：换一台屏幕尺寸不同的设备、或者转个屏，
     * 位置还能落在相对的地方（不会跑到屏幕外面）。
     */
    var floatingX: Float
        get() = prefs.getFloat(KEY_FLOAT_X, 1f)
        set(v) = prefs.edit().putFloat(KEY_FLOAT_X, v.coerceIn(0f, 1f)).apply()

    var floatingY: Float
        get() = prefs.getFloat(KEY_FLOAT_Y, 1f)
        set(v) = prefs.edit().putFloat(KEY_FLOAT_Y, v.coerceIn(0f, 1f)).apply()

    /**
     * **按键震动开关**（默认开）。
     *
     * 关掉之后**所有**按键反馈都不震：字母、底栏、长按挪光标、退格连删。
     * 震动是「按对了没有」的即时反馈，单手小键尤其需要；
     * 但它也真的有人受不了（会议、深夜、戴手套），所以得能关。
     *
     * 改完**下次弹键盘生效**（跟键盘布局一样——服务常驻，不会为改设置重建）。
     */
    var hapticEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_HAPTIC_ENABLED, v).apply()

    // ------------------------------------------------------------------
    // 端侧重排
    // ------------------------------------------------------------------

    /** 要不要用端侧 ONNX 重排模型。 */
    var rerankEnabled: Boolean
        get() = prefs.getBoolean(KEY_RERANK_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_RERANK_ENABLED, v).apply()

    // ------------------------------------------------------------------
    // 语音输入
    // ------------------------------------------------------------------

    /** 要不要启用「按住空格说话」。 */
    var voiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_ASR_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ASR_ENABLED, v).apply()

    /**
     * 语音识别接口地址。
     *
     * 要填**语音识别**接口，不是大模型对话接口——填错的话对方回 404。
     *
     * - OpenAI 兼容：`.../v1/audio/transcriptions`
     * - MiniMax：`https://api.minimax.cn/v1/speech_to_text`
     * - 火山方舟 Agent Plan：`wss://openspeech.bytedance.com/api/v3/plan/sauc/bigmodel_nostream`
     */
    var asrEndpoint: String
        get() = prefs.getString(KEY_ASR_ENDPOINT, "") ?: ""
        set(v) = prefs.edit().putString(KEY_ASR_ENDPOINT, v.trim()).apply()

    /**
     * 语音识别的接口形态。
     *
     * - `multipart`：OpenAI 兼容与 MiniMax 都是这个（字段 `model` + `file`）
     * - `json`：通用 JSON，base64 音频 + `sample_rate`
     * - `volc-ws`：火山方舟 Agent Plan，WebSocket + 二进制帧
     * - `auto`：按地址自动判断（老配置用的默认，够用但不精确）
     *
     * 为什么要有它：**MiniMax 的形状跟 OpenAI 一模一样，只是路径不同**
     * （`/v1/speech_to_text` 而不是 `/v1/audio/transcriptions`）。
     * 靠地址猜会把 MiniMax 误判成 JSON 模式，发过去对方直接 400。
     */
    var asrProtocol: String
        get() = prefs.getString(KEY_ASR_PROTOCOL, AsrProtocol.PROTOCOL_AUTO) ?: AsrProtocol.PROTOCOL_AUTO
        set(v) = prefs.edit().putString(KEY_ASR_PROTOCOL, v).apply()

    /** ASR 模型名。 */
    var asrModel: String
        get() = prefs.getString(KEY_ASR_MODEL, "") ?: ""
        set(v) = prefs.edit().putString(KEY_ASR_MODEL, v.trim()).apply()

    /** ASR 的 key。 */
    var asrApiKey: String
        get() = prefs.getString(KEY_ASR_API_KEY, "") ?: ""
        set(v) = prefs.edit().putString(KEY_ASR_API_KEY, v.trim()).apply()

    /** 识别语言。 */
    var asrLanguage: String
        get() = prefs.getString(KEY_ASR_LANGUAGE, "zh") ?: "zh"
        set(v) = prefs.edit().putString(KEY_ASR_LANGUAGE, v.trim()).apply()

    /**
     * 火山方舟的资源 ID（别的服务商不用填）。
     *
     * **不是模型名**——模型名填 `doubao-seed-asr-2.0`，资源 ID 填
     * `volc.seedasr.sauc.duration`（小时版）。留空时引擎用这个默认值。
     */
    var asrResourceId: String
        get() = prefs.getString(KEY_ASR_RESOURCE_ID, "") ?: ""
        set(v) = prefs.edit().putString(KEY_ASR_RESOURCE_ID, v.trim()).apply()

    /**
     * 要不要边说边出字（只对火山方舟有效）。
     *
     * 默认开：说话过程中把识别到的字实时写进输入框。
     * 关掉后走 `bigmodel_nostream`——说完才出字，但最终结果最准。
     */
    var asrStreaming: Boolean
        get() = prefs.getBoolean(KEY_ASR_STREAMING, true)
        set(v) = prefs.edit().putBoolean(KEY_ASR_STREAMING, v).apply()

    // ------------------------------------------------------------------
    // 自动纠错
    // ------------------------------------------------------------------

    /** 要不要做自动纠错。 */
    var correctEnabled: Boolean
        get() = prefs.getBoolean(KEY_CORRECT_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_CORRECT_ENABLED, v).apply()

    /**
     * **随打随纠**：输入过程中（拼音还没上屏）就让云端检查整句的同音错字。
     *
     * 默认开（但还受「启用云端功能」总开关和「启用自动纠错」约束）。
     * 关掉之后仍然做「按上文消歧」，只是不再请求/采用整句修正。
     */
    var sentenceCorrectEnabled: Boolean
        get() = prefs.getBoolean(KEY_CORRECT_SENTENCE, true)
        set(v) = prefs.edit().putBoolean(KEY_CORRECT_SENTENCE, v).apply()

    /**
     * 纠错结果怎么落地：
     * - `false`：只在候选栏给一个「纠错建议」，用户点了才改（安全）
     * - `true`：识别出明显错别字就直接改掉（快，但有误改风险）
     */
    var correctAutoApply: Boolean
        get() = prefs.getBoolean(KEY_CORRECT_AUTO, false)
        set(v) = prefs.edit().putBoolean(KEY_CORRECT_AUTO, v).apply()

    // ------------------------------------------------------------------
    // 剪贴板
    // ------------------------------------------------------------------

    /**
     * 要不要把**剪贴板里的内容**摆进候选栏。
     *
     * 默认开：用户复制一段东西，切回来就能直接上屏（点一下或按空格）。
     *
     * 关掉之后完全不读剪贴板——介意的话可以在设置里关掉。
     */
    var clipboardEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_CLIPBOARD_ENABLED, v).apply()

    // ------------------------------------------------------------------

    /**
     * **导出**：当前全部已保存的设置，给配置备份用。
     *
     * 去掉 `migrated.legacy`：那是本机的内部迁移标记，
     * 搬到另一台设备上没意义，写进去还会让新机误以为已经迁过了。
     */
    fun exportValues(): Map<String, Any?> =
        prefs.all.filterKeys { it != KEY_MIGRATED }

    /**
     * **导入**：用备份里的值覆盖设置。
     *
     * 只覆盖备份里有的 key：备份没带的项保持本机原样
     * （换机时那一项没备份到，不至于把新机配置也弄丢）。
     * `migrated.legacy` 永远不写。
     */
    fun importValues(values: Map<String, Any?>) {
        val editor = prefs.edit()
        for ((key, value) in values) {
            if (key == KEY_MIGRATED) continue
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                // JSON 里的数字一律解析成 Double/Long；Float 配置（
                // 键盘高度、宽度比例、温度）到这里要转回 Float。
                is Double -> editor.putFloat(key, value.toFloat())
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                // 其它类型（StringSet 等）目前没有；有也要显式支持，
                // 不能悄悄转成字符串把配置写坏。
            }
        }
        editor.apply()
    }

    /**
     * 把老版本的配置搬过来。
     *
     * 以前没有设置界面，云端联想是用 adb 往 `lexeme.xml` 里写的
     * （文件 `lexeme`，键 `enabled` / `endpoint`）。
     * 现在换到统一的 `shuangpin_settings`，第一次进来时搬一次，
     * 别让用户重新配一遍。
     */
    private fun migrateLegacy() {
        if (prefs.getBoolean(KEY_MIGRATED, false)) return
        try {
            val legacy = appContext.getSharedPreferences("lexeme", Context.MODE_PRIVATE)
            val endpoint = legacy.getString("endpoint", "") ?: ""
            if (endpoint.isNotBlank()) {
                prefs.edit()
                    .putString(KEY_LLM_ENDPOINT, endpoint)
                    .putBoolean(KEY_LLM_ENABLED, legacy.getBoolean("enabled", false))
                    .apply()
            }
        } catch (ignored: Throwable) {
            // 搬不过去就算了，用户在设置页重填一遍而已
        }
        prefs.edit().putBoolean(KEY_MIGRATED, true).apply()
    }

    /**
     * 协议已经改成「自动识别」：老配置里的 service/openai/anthropic、
     * volc-ws/multipart/json 一律归到 auto。用户不用再选，识别规则见
     * LexemeClient.doAuto 与 AsrProtocol.uploadFor。
     *
     * 放在类末尾（属性全部声明完之后）才能安全读写 [llmProtocol] / [asrProtocol]。
     */
    init {
        if (llmProtocol != PROTOCOL_AUTO) llmProtocol = PROTOCOL_AUTO
        if (asrProtocol != AsrProtocol.PROTOCOL_AUTO) asrProtocol = AsrProtocol.PROTOCOL_AUTO
    }

    companion object {
        private const val PREFS = "shuangpin_settings"
        private const val KEY_MIGRATED = "migrated.legacy"

        const val KEY_LLM_ENABLED = "llm.enabled"
        const val KEY_LLM_PROTOCOL = "llm.protocol"
        const val KEY_LLM_ENDPOINT = "llm.endpoint"
        const val KEY_LLM_MODEL = "llm.model"
        const val KEY_LLM_API_KEY = "llm.apiKey"
        const val KEY_LLM_TEMPERATURE = "llm.temperature"

        const val KEY_SUPER_SUGGEST = "super.suggest"

        const val KEY_VOICE_POLISH = "voice.polish"

        const val KEY_CORRECT_SENTENCE = "correct.sentence"

        const val KEY_RERANK_ENABLED = "rerank.enabled"

        const val KEY_THEME_MODE = "theme.mode"

        /** 自动主题（跟随手机浅色/深色模式）。 */
        const val THEME_AUTO = "auto"

        /** 固定亮色主题。 */
        const val THEME_LIGHT = "light"

        /** 固定暗色主题。 */
        const val THEME_DARK = "dark"

        const val KEY_KEY_LAYOUT = "key.layout"

        /** 全键盘。 */
        const val KEY_LAYOUT_FULL = "full"

        /** 单手·右手。 */
        const val KEY_LAYOUT_RIGHT = "right"

        /** 单手·左手。 */
        const val KEY_LAYOUT_LEFT = "left"

        const val KEY_FINAL_ARRANGE = "key.finalArrange"

        /** 键盘高度倍数（竖屏）。 */
        const val KEY_KB_HEIGHT_SCALE = "key.heightScale"

        /** 键盘高度倍数（横屏，跟竖屏分开存）。 */
        const val KEY_KB_HEIGHT_SCALE_LAND = "key.heightScale.landscape"

        /** 单手模式键盘宽度比例（竖屏）。 */
        const val KEY_KB_WIDTH_RATIO = "key.widthRatio"

        /** 单手模式键盘宽度比例（横屏，跟竖屏分开存）。 */
        const val KEY_KB_WIDTH_RATIO_LAND = "key.widthRatio.landscape"

        /** 按键震动开关。 */
        const val KEY_HAPTIC_ENABLED = "key.haptic"

        /** 键盘高度倍数的默认值（竖屏，1.0 = 标准高度）。 */
        const val DEFAULT_KB_HEIGHT_SCALE = 1f

        /**
         * 键盘高度倍数的默认值（横屏）。
         *
         * 横屏能用的高度本来就少（手机横屏只有 360 dp 左右），
         * 默认压到 0.55（≈119 dp）：三排字母 + 底栏刚好能排下，
         * 再往上就会盖掉大半个屏幕（用户实测反馈「还是太高」）。
         */
        const val DEFAULT_KB_HEIGHT_SCALE_LAND = 0.55f

        /** 键盘高度倍数的下限（竖屏，0.7 = 矮一点，拇指不用挪那么远）。 */
        const val MIN_KB_HEIGHT_SCALE = 0.7f

        /** 键盘高度倍数的下限（横屏，0.55 ≈ 119 dp，紧凑布局的硬下限）。 */
        const val MIN_KB_HEIGHT_SCALE_LAND = 0.55f

        /** 键盘高度倍数的上限（1.4 = 高一点，键大）。 */
        const val MAX_KB_HEIGHT_SCALE = 1.4f

        /** 取当前方向的高度下限。 */
        fun minKbHeightScale(landscape: Boolean): Float =
            if (landscape) MIN_KB_HEIGHT_SCALE_LAND else MIN_KB_HEIGHT_SCALE

        /** 取当前方向的默认高度。 */
        fun defaultKbHeightScale(landscape: Boolean): Float =
            if (landscape) DEFAULT_KB_HEIGHT_SCALE_LAND else DEFAULT_KB_HEIGHT_SCALE

        /** 单手模式宽度比例的默认值（跟键盘里的标准值一致）。 */
        const val DEFAULT_KB_WIDTH_RATIO = 0.80f

        /** 单手模式宽度比例的下限。 */
        const val MIN_KB_WIDTH_RATIO = 0.50f

        /** 单手模式宽度比例的上限。 */
        const val MAX_KB_WIDTH_RATIO = 1.0f

        /** 韵母位固定在小鹤标准键位（默认）。 */
        const val FINAL_ARRANGE_FIXED = "fixed"

        /** 韵母位按拇指侧重排。 */
        const val FINAL_ARRANGE_THUMB = "thumb"

        /** 按完声母后不再切换显示韵母（盲打提速）。 */
        const val FINAL_ARRANGE_HIDE = "hide"

        /**
         * 用户自学习词库的文件名（放在应用私有目录里）。
         *
         * 输入法服务和设置页都要用它——设置页的「清空已学词条」得删同一个文件。
         */
        const val USER_DICT_FILE = "user_dict.tsv"

        /**
         * 单字偏好文件名（放在应用私有目录里）。
         *
         * 跟用户词库并存但**不能合并**：那个是「拼音 → 词」，这个是「音节 → 字」，
         * 一条记录只能属于其中一种，混著存会使两边的解析都变脆。
         */
        const val CHAR_PREF_FILE = "char_pref.tsv"

        /**
         * 形码（笔顺）习惯文件名。
         *
         * 用户自己的起笔/收笔习惯（「ying + 乙丿 → 颖」）。
         */
        const val STROKE_HABIT_FILE = "stroke_habit.tsv"

        const val KEY_ASR_ENABLED = "asr.enabled"
        const val KEY_ASR_ENDPOINT = "asr.endpoint"
        const val KEY_ASR_PROTOCOL = "asr.protocol"
        const val KEY_ASR_MODEL = "asr.model"
        const val KEY_ASR_API_KEY = "asr.apiKey"
        const val KEY_ASR_LANGUAGE = "asr.language"
        const val KEY_ASR_RESOURCE_ID = "asr.resourceId"
        const val KEY_ASR_STREAMING = "asr.streaming"

        const val KEY_CORRECT_ENABLED = "correct.enabled"
        const val KEY_CORRECT_AUTO = "correct.autoApply"

        const val KEY_CLIPBOARD_ENABLED = "clipboard.enabled"

        const val KEY_FLOAT_X = "float.x"
        const val KEY_FLOAT_Y = "float.y"

        /** 自建服务协议。 */
        /**
         * 自动识别协议（默认）：用户只要填地址，不用选协议形状。
         */
        const val PROTOCOL_AUTO = "auto"

        const val PROTOCOL_SERVICE = "service"

        /** OpenAI 兼容协议（任意厂商，地址填 base）。 */
        const val PROTOCOL_OPENAI = "openai"

        /** Anthropic 兼容协议（任意厂商，地址填 base）。 */
        const val PROTOCOL_ANTHROPIC = "anthropic"
    }
}
