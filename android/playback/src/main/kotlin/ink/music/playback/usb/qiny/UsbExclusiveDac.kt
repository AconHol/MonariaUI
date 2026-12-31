// After Qiny by Evilgodxu (MIT, see NOTICE): takes a USB DAC over from the system and sets it up for a sampling rate.
package ink.music.playback.usb.qiny

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import ink.music.playback.usb.UsbDac
import ink.music.playback.usb.UsbIsoNative
import ink.music.playback.usb.UsbStream

private const val LOG_TAG = "UsbExclusiveDac"

/**
 * claimInterface(force) takes the driver of the system off the device, so the device is gone for every other app until
 * [close]. The control interface and the streaming interface have to be taken over together.
 */
internal class UsbExclusiveDac private constructor(
    private val device: UsbDevice,
    private val descriptors: UsbAudioDevice,
    private val connection: UsbDeviceConnection,
    private val claimed: List<UsbInterface>,
) : UsbDac {
    override val key = "${device.vendorId}:${device.productId}"
    override val formats get() = descriptors.outputs

    private val control = UsbAudioControl(connection, descriptors)
    private var closed = false
    /** The streaming interface in use, 0 for none. */
    private var streaming = 0
    private val clockRates = HashMap<Int, List<Int>>()

    /** What the descriptors and (UAC2) the clock name. Asked for once: a request while music plays can be heard on some DACs. */
    override val rates: List<Int> by lazy {
        val declared = formats.flatMap {
            if (it.continuousRates) usbAudioRatesInRange(it.minRate.toLong(), it.maxRate.toLong(), 0L) else it.rates
        }
        val clocks = if (descriptors.uacVersion != 2) emptyList() else formats.mapNotNull { clockOf(it) }.distinct().flatMap(::ratesOf)
        (declared + clocks).filter { it > 0 }.distinct().sorted()
    }

    private fun clockOf(format: UsbAudioOutputFormat) = descriptors.resolveClockSource(format.clockId) { control.selectedClockPin(it) }.takeIf { it != 0 }
    private fun ratesOf(clock: Int) = clockRates.getOrPut(clock) { control.readClockRates(clock) }

    /**
     * Gets the device ready. The order is Qiny's: back to alternate setting 0, 50 ms; UAC2: the clock; the alternate
     * setting, 50 ms; the rate once more, as some devices forget it on the way. UAC1 has the rate at the endpoint.
     */
    override fun prepare(format: UsbAudioOutputFormat, rate: Int): Boolean {
        if (closed) return false
        val ready = if (descriptors.uacVersion == 2) prepareUac2(format, rate) else prepareUac1(format, rate)
        if (!ready) idle()
        return ready
    }

    private fun prepareUac2(format: UsbAudioOutputFormat, rate: Int): Boolean {
        val clock = clockOf(format) ?: return false
        val supported = ratesOf(clock)
        if (supported.isNotEmpty() && rate !in supported) return false
        idle()
        Thread.sleep(SETTLE_MS)
        val set = control.setClockRate(clock, rate)
        // (0: the device does not say, which is no reason to give up)
        if (set != 0 && set != rate) return false
        if (!select(format.interfaceNumber, format.altSetting)) return false
        Thread.sleep(SETTLE_MS)
        val now = control.readClockRate(clock)
        if (now == 0 || now == rate) return true
        return control.setClockRate(clock, rate).let { it == 0 || it == rate }
    }

    private fun prepareUac1(format: UsbAudioOutputFormat, rate: Int): Boolean {
        if (!format.supportsRate(rate)) return false
        idle()
        Thread.sleep(SETTLE_MS)
        val settable = format.rateControlOnEndpoint || format.continuousRates || format.rates.size > 1
        if (settable) control.setEndpointRate(format.endpointAddress, rate)
        if (!select(format.interfaceNumber, format.altSetting)) return false
        Thread.sleep(SETTLE_MS)
        return !settable || control.setEndpointRate(format.endpointAddress, rate).let { it == 0 || it == rate }
    }

    override fun open(format: UsbAudioOutputFormat, rate: Int, ringFrames: Int, gain: Float): UsbStream? {
        if (closed) return null
        val handle = UsbIsoNative.open(connection.fileDescriptor, format.endpointAddress, format.channels, format.subslotBytes, format.bitResolution,
            format.maxPacketBytes, format.interval, format.feedbackEndpoint, format.feedbackMaxPacketBytes, rate, ringFrames, gain)
        return if (handle == 0L) null else NativeStream(handle)
    }

    private class NativeStream(private var handle: Long) : UsbStream {
        override fun write(pcm: java.nio.ByteBuffer): Int {
            val taken = if (handle == 0L) -1 else UsbIsoNative.write(handle, pcm, pcm.position(), pcm.remaining())
            if (taken > 0) pcm.position(pcm.position() + taken)
            return taken
        }
        override fun setPaused(paused: Boolean) { if (handle != 0L) UsbIsoNative.setPaused(handle, paused) }
        override fun setGain(gain: Float) { if (handle != 0L) UsbIsoNative.setGain(handle, gain) }
        override fun flush() { if (handle != 0L) UsbIsoNative.flush(handle) }
        override fun stats(out: LongArray) { if (handle != 0L) UsbIsoNative.stats(handle, out) }
        override fun close(settle: Boolean) { if (handle != 0L) UsbIsoNative.close(handle, settle); handle = 0L }
    }

    private val volumeUnit by lazy { formats.firstNotNullOfOrNull(descriptors::playbackFeatureUnit) }
    /** The volume the device had when it was taken over: it is left as it was found. */
    private var volumeBefore: Int? = null

    override val volumeRange by lazy { if (closed) null else volumeUnit?.let(control::readVolumeRange) }

    override fun setVolume(value: Int): Boolean {
        val unit = volumeUnit
        if (closed || unit == null) return false
        if (volumeBefore == null) volumeBefore = control.currentVolume(unit)
        return control.setVolume(unit, value)
    }

    private fun idle() {
        if (streaming != 0) select(streaming, 0)
    }

    private fun select(number: Int, setting: Int): Boolean {
        val target = (0 until device.interfaceCount).map(device::getInterface).firstOrNull { it.id == number && it.alternateSetting == setting }
        val done = target != null && connection.setInterface(target)
        streaming = if (done && setting != 0) number else 0
        return done
    }

    override fun close() {
        if (closed) return
        idle()
        val unit = volumeUnit; val before = volumeBefore
        if (unit != null && before != null) control.setVolume(unit, before)
        closed = true
        // releaseInterface gives each one back to the driver of the system
        claimed.asReversed().forEach { runCatching { connection.releaseInterface(it) } }
        runCatching { connection.close() }
    }

    companion object {
        private const val SETTLE_MS = 50L

        fun attached(manager: UsbManager): List<UsbDevice> =
            runCatching { manager.deviceList.values.filter(UsbAudioInterfaces::isUsbAudioOutput) }.getOrDefault(emptyList())

        fun nameOf(device: UsbDevice): String = device.productName?.trim()?.takeIf(String::isNotEmpty) ?: device.manufacturerName?.trim()?.takeIf(String::isNotEmpty) ?: "USB"

        /** Null if the device cannot be had or has nothing that plays PCM. */
        fun open(manager: UsbManager, device: UsbDevice): UsbExclusiveDac? {
            if (!UsbIsoNative.available || !manager.hasPermission(device)) return null
            val connection = manager.openDevice(device) ?: return null
            val claimed = mutableListOf<UsbInterface>()
            try {
                for (part in UsbAudioInterfaces.playbackInterfaces(device)) {
                    check(connection.claimInterface(part, true)) { "interface ${part.id} is held by another" }
                    claimed += part
                }
                val parsed = UsbAudioDescriptorParser.parse(checkNotNull(connection.rawDescriptors))
                check(claimed.isNotEmpty() && parsed.uacVersion != 0 && parsed.outputs.any { it.formatTag == 1 }) { "no PCM output" }
                return UsbExclusiveDac(device, parsed, connection, claimed)
            } catch (failure: Exception) {
                Log.w(LOG_TAG, "The USB device could not be taken over", failure)
                claimed.asReversed().forEach { runCatching { connection.releaseInterface(it) } }
                runCatching { connection.close() }
                return null
            }
        }
    }
}
