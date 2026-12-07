package com.shuangpin.ime.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.shuangpin.engine.AsrProtocol

/**
 * 语音输入的流程控制。
 *
 * 移植自「极简语音输入法 Minimal Voice IME」（@科技小辛，MIT）的 `MinimalVoiceIME`
 * 里的录音/识别那一段，
 * 砍掉了：本地模型、流式中间结果、失败重试、蓝牙 SCO、剪贴板历史、
 * 口语整理（那部分跟本项目的「大模型可配置」重复了）。
 *
 * 流程：
 * ```
 * start()  → 录音中（用户按住空格）
 * stop()   → 松手 → 上传识别 → 回调文本
 * ```
 */
class VoiceController(
    private val context: Context,
    /** 状态变化（用来在候选栏上显示「录音中…」）。 */
    private val onState: (State) -> Unit,
    /** 识别结果。 */
    private val onText: (String) -> Unit,
    /** 出错。 */
    private val onError: (String) -> Unit,
    /** 流式中间结果（累积文本）；没开流式的服务商不会调。 */
    private val onPartial: (String) -> Unit = {},
) {

    /** 语音的状态。 */
    enum class State {
        /** 空闲。 */
        IDLE,

        /** 正在录音。 */
        RECORDING,

        /** 录音结束，正在识别。 */
        RECOGNIZING,
    }

    private val main = Handler(Looper.getMainLooper())
    private val recorder = AudioRecorder()

    @Volatile
    private var engine: AsrEngine? = null

    @Volatile
    var state: State = State.IDLE
        private set

    val isRecording: Boolean get() = state == State.RECORDING

    val isBusy: Boolean get() = state != State.IDLE

    /**
     * 开始录音。
     *
     * @param config 识别配置
     * @return false 表示起不来（配置不全 / 麦克风被占用 / 权限没给）
     */
    fun start(config: AsrConfig): Boolean {
        if (isBusy) return false
        if (!config.isUsable) {
            val why = if (config.protocol == AsrProtocol.PROTOCOL_VOLC_WS) {
                "火山方舟的语音要填 Agent Plan 的专属 API Key，去设置里配一下"
            } else {
                "没填语音识别接口地址，去设置里配一下"
            }
            onError(why)
            return false
        }
        val onResult: (AsrResult) -> Unit = { result ->
            main.post {
                state = State.IDLE
                // **必须通知出去**：不通知的话界面会一直停在「识别中…」
                onState(State.IDLE)
                if (result.ok) {
                    onText(result.text!!)
                } else {
                    onError(result.error ?: "识别失败")
                }
            }
        }
        // 火山方舟 Agent Plan 走 WebSocket + 二进制帧，其余走 HTTP 一次性上传。
        val onEnginePartial: (String) -> Unit = { partial ->
            main.post { onPartial(partial) }
        }
        // 自动识别：wss:// 走火山 WS 协议，其余交给 HTTP 引擎按地址判断。
        val useVolc = AsrProtocol.isWebSocket(config.protocol, config.endpoint)
        val e: AsrEngine = if (useVolc) {
            VolcAsrEngine(config, onResult, onEnginePartial)
        } else {
            HttpAsrEngine(config, onResult)
        }
        engine = e

        val ok = recorder.start(context, object : AudioRecorder.Listener {
            override fun onPcm(data: ByteArray, length: Int) {
                e.feed(data, length)
            }

            override fun onError(message: String) {
                main.post {
                    state = State.IDLE
                    onError(message)
                }
            }
        })
        if (!ok) {
            e.cancel()
            engine = null
            state = State.IDLE
            return false
        }
        state = State.RECORDING
        onState(State.RECORDING)
        return true
    }

    /** 松手：结束录音，去识别。 */
    fun stop() {
        if (state != State.RECORDING) return
        recorder.stop()
        state = State.RECOGNIZING
        onState(State.RECOGNIZING)
        engine?.finish()
    }

    /** 放弃这次语音（比如手势被打断、用户按了别的键）。 */
    fun cancel() {
        if (state == State.IDLE) return
        recorder.stop()
        engine?.cancel()
        engine = null
        state = State.IDLE
        onState(State.IDLE)
    }
}
