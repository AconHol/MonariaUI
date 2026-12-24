package ink.music.playback

import ink.music.core.model.EinkMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EinkDeviceTest {
    @Test fun detectsEinkBrandsCaseInsensitively() {
        for (brand in listOf("Onyx", "BOOX", "iReader", "Bigme", "Meebook", "Boyue", "Likebook",
            "Hanvon", "Dasung", "Moaan", "PocketBook", "Kobo", "Tolino")) {
            assertTrue(brand, EinkDevice.matches("Vendor", "$brand reader", "X1"))
            assertTrue(brand, EinkDevice.matches("$brand reader", "Vendor", "X1"))
        }
    }

    @Test fun hisenseRequiresAnEinkModel() {
        for (model in listOf("hlte203t", "A5", "A6", "A7", "A9")) {
            assertTrue(model, EinkDevice.matches("Hisense", "Hisense", model))
        }
        assertFalse(EinkDevice.matches("Hisense", "Hisense", "U50"))
        assertFalse(EinkDevice.matches("Samsung", "Samsung", "A5"))
    }

    @Test fun manualModesOverrideDeviceDetection() {
        assertTrue(EinkDevice.enabled(EinkMode.ON))
        assertFalse(EinkDevice.enabled(EinkMode.OFF))
    }
}
