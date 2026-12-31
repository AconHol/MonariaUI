package ink.music.playback

import android.media.AudioDeviceInfo.*
import ink.music.core.model.OutputKind
import org.junit.Assert.*
import org.junit.Test

/** 音频设备断开时暂停: which of the devices that went away the music was playing on. */
class OutputDevicesTest {
    private val speaker = OutputDevices.Device(1, TYPE_BUILTIN_SPEAKER, "phone")
    private val buds = OutputDevices.Device(2, TYPE_BLUETOOTH_A2DP, "buds")
    private val wire = OutputDevices.Device(3, TYPE_WIRED_HEADPHONES, "phone")
    private val screen = OutputDevices.Device(4, TYPE_HDMI, "screen")

    @Test fun theOneThatPlays() {
        val devices = OutputDevices().apply { listOf(speaker, buds, screen).forEach(::add); routed = setOf(2) }
        assertEquals(emptyList<Any>(), devices.remove(listOf(4)))
        assertEquals(listOf(buds), devices.remove(listOf(2)))
    }

    @Test fun theOneConnectedLastWhereTheSystemDoesNotSay() {
        val devices = OutputDevices().apply { listOf(speaker, buds, wire).forEach(::add) }
        assertEquals(emptyList<Any>(), devices.remove(listOf(2)))
        assertEquals(listOf(wire), devices.remove(listOf(3)))
        assertEquals("only the phone is left", emptyList<Any>(), devices.remove(listOf(1)))
    }

    @Test fun whatTheStatisticsCallIt() {
        val devices = OutputDevices()
        assertEquals(null, devices.kind())
        devices.add(speaker); assertEquals(OutputKind.SPEAKER, devices.kind())
        devices.add(wire); devices.add(buds); assertEquals(OutputKind.BLUETOOTH, devices.kind())
        devices.routed = setOf(1); assertEquals("sent back to the phone while the buds stay connected", OutputKind.SPEAKER, devices.kind())
        devices.routed = setOf(1, 3); assertEquals(OutputKind.WIRED, devices.kind())
        devices.add(screen); devices.routed = setOf(4); assertEquals(OutputKind.OTHER, devices.kind())
    }

    @Test fun aCodecChangeIsNoDisconnection() {
        val devices = OutputDevices().apply { listOf(speaker, buds).forEach(::add) }
        assertEquals(listOf(buds), devices.remove(listOf(2)))
        assertFalse(devices.back(buds))
        devices.add(buds.copy(id = 9))
        assertTrue(devices.back(buds))
    }
}
