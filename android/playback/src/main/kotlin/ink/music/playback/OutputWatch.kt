package ink.music.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import ink.music.core.model.OutputKind

/**
 * 音频设备断开时暂停: tells when the headphones, speaker, screen or car the music plays on are gone. The system has a
 * broadcast of its own for this, which the player follows as well; it comes sooner, but not on every phone and not for
 * every kind of device. Main thread.
 */
internal class OutputWatch(context: Context, private val ignoreUsb: () -> Boolean, private val gone: () -> Unit) : AudioDeviceCallback() {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val devices = OutputDevices()

    fun start() = audio.registerAudioDeviceCallback(this, main)
    fun stop() { audio.unregisterAudioDeviceCallback(this); main.removeCallbacksAndMessages(null) }

    /** What the music plays on, as the statistics name it; null while it is not known. */
    fun kind(): OutputKind? = devices.kind()

    /** What the system plays music on now; null where it does not say (before Android 13). */
    private fun routed(): Set<Int>? = if (Build.VERSION.SDK_INT < 33) null else runCatching {
        audio.getAudioDevicesForAttributes(MUSIC).mapTo(HashSet()) { it.id }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
        added.filter { it.isSink }.forEach { devices.add(OutputDevices.Device(it.id, it.type, it.productName?.toString().orEmpty())) }
        settle()
    }

    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
        val lost = devices.remove(removed.filter { it.isSink }.map { it.id }).filterNot { ignoreUsb() && it.type in OutputDevices.USB }
        settle()
        // Bluetooth that changes its codec leaves and comes straight back
        if (lost.isNotEmpty()) main.postDelayed({ if (lost.none(devices::back)) gone() }, BACK_MS)
    }

    /** The music starts, or the devices changed: which one it plays on is known a moment later. */
    fun settle() {
        main.removeCallbacks(look)
        main.postDelayed(look, SETTLE_MS)
    }
    private val look = Runnable { devices.routed = routed() }

    companion object {
        private const val BACK_MS = 200L
        private const val SETTLE_MS = 700L
        val MUSIC: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    }
}

/** The outputs that are connected, and the one that plays. */
internal class OutputDevices {
    data class Device(val id: Int, val type: Int, val name: String)

    private val there = LinkedHashMap<Int, Device>()
    /** The ids the system plays on, null if it does not say: then it is the one connected last. */
    var routed: Set<Int>? = null

    fun add(device: Device) { there.remove(device.id); there[device.id] = device }

    /** The devices among [ids] that the music was playing on. */
    fun remove(ids: Collection<Int>): List<Device> {
        val used = routed ?: setOfNotNull(there.values.lastOrNull { it.type in OUTSIDE }?.id)
        return ids.mapNotNull(there::remove).filter { it.id in used && it.type in OUTSIDE }
    }

    /** Of several that play at once, the one that is not the phone. */
    fun kind(): OutputKind? {
        val used = routed?.mapNotNull(there::get) ?: listOfNotNull(there.values.lastOrNull { it.type in OUTSIDE } ?: there.values.firstOrNull())
        return when ((used.find { it.type in OUTSIDE } ?: used.firstOrNull() ?: return null).type) {
            in USB -> OutputKind.USB
            in WIRE -> OutputKind.WIRED
            in WIRELESS -> OutputKind.BLUETOOTH
            in OUTSIDE -> OutputKind.OTHER
            else -> OutputKind.SPEAKER
        }
    }

    fun back(device: Device) = there.values.any { it.type == device.type && it.name == device.name }

    companion object {
        val USB = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET)
        val WIRE = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE)
        val WIRELESS = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST)
        /** Everything but the phone itself. */
        val OUTSIDE = USB + WIRE + WIRELESS + setOf(
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_IP)
    }
}
