package ink.music.core.contract

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** USB 独占输出：由应用直接驱动 USB 解码器，不经过系统混音。开关是 `AppSettings.usbExclusive`。 */
interface UsbExclusiveOutput {
    val state: StateFlow<UsbOutputState>
    /** 已连接的解码器还没有授权时，弹出系统的授权窗口；上次无法使用时，再试一次。 */
    fun askPermission()
}

data class UsbOutputState(val stage: Stage = Stage.ABSENT, val device: String = "", val bits: Int = 0, val rate: Int = 0) {
    enum class Stage {
        /** 没有接入 USB 解码器，或功能未开启。 */
        ABSENT,
        NEEDS_PERMISSION,
        /** 已接入，播放时使用。 */
        READY,
        /** 正在独占，[bits] 与 [rate] 是送给解码器的格式。 */
        ACTIVE,
        /** 无法使用，音乐按普通方式播放；重新接入或 [askPermission] 后再试。 */
        FAILED,
    }
}

object NoUsbExclusiveOutput : UsbExclusiveOutput {
    override val state: StateFlow<UsbOutputState> = MutableStateFlow(UsbOutputState())
    override fun askPermission() {}
}
