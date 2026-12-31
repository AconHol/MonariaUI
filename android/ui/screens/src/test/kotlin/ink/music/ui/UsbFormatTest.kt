package ink.music.ui

import ink.music.core.contract.UsbOutputState
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbFormatTest {
    @Test fun asTheDacShowsIt() {
        fun format(bits: Int, rate: Int) = usbFormat(UsbOutputState(UsbOutputState.Stage.ACTIVE, "USB DAC", bits, rate))
        assertEquals("16 bit / 44.1 kHz", format(16, 44_100)); assertEquals("24 bit / 96 kHz", format(24, 96_000))
        assertEquals("32 bit / 352.8 kHz", format(32, 352_800)); assertEquals("24 bit / 176.4 kHz", format(24, 176_400))
    }
}
