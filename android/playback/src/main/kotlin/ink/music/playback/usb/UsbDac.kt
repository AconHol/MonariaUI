package ink.music.playback.usb

import ink.music.playback.usb.qiny.HardwareVolumeRange
import ink.music.playback.usb.qiny.UsbAudioOutputFormat
import java.nio.ByteBuffer

/** A USB DAC that this app has to itself. Everything here belongs to the playback thread. */
internal interface UsbDac {
    val key: String
    val formats: List<UsbAudioOutputFormat>
    /** The sampling rates it names; empty if it names none. */
    val rates: List<Int>
    /** Its own volume control, if it has one, in 1/256 dB. */
    val volumeRange: HardwareVolumeRange?
    fun setVolume(value: Int): Boolean
    fun prepare(format: UsbAudioOutputFormat, rate: Int): Boolean
    fun open(format: UsbAudioOutputFormat, rate: Int, ringFrames: Int, gain: Float): UsbStream?
    fun close()
}

/** The way audio takes to it. */
internal interface UsbStream {
    /** Takes what there is room for, never waits; gives the bytes taken, or -1 once the device is gone. */
    fun write(pcm: ByteBuffer): Int
    fun setPaused(paused: Boolean)
    fun setGain(gain: Float)
    /** Forgets what has not left yet, and counts from zero. */
    fun flush()
    /** Frames played, frames waiting, times it ran dry. */
    fun stats(out: LongArray)
    /** [settle]: fade out and rest in silence first, so that nothing clicks. */
    fun close(settle: Boolean)
}

/** src/main/cpp/usb_bridge.cpp. Java's own USB interface has no isochronous transfers. */
internal object UsbIsoNative {
    val available: Boolean by lazy {
        try { System.loadLibrary("monaria_usb"); true } catch (_: UnsatisfiedLinkError) { false } catch (_: SecurityException) { false }
    }

    external fun open(fd: Int, endpoint: Int, channels: Int, slotBytes: Int, bits: Int, packetBytes: Int, interval: Int,
        feedbackEndpoint: Int, feedbackBytes: Int, rate: Int, ringFrames: Int, gain: Float): Long
    external fun write(handle: Long, pcm: ByteBuffer, position: Int, bytes: Int): Int
    external fun setPaused(handle: Long, paused: Boolean)
    external fun setGain(handle: Long, gain: Float)
    external fun flush(handle: Long)
    external fun close(handle: Long, settle: Boolean)
    external fun stats(handle: Long, out: LongArray)
}
