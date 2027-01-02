package ink.music.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import ink.music.core.testing.FakeBackend
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWindowManagerGlobal
import org.robolectric.util.ReflectionHelpers

/**
 * The keyboard put away stays away, also where the system gives the focus back to the field. (There is no keyboard here:
 * it comes each time the field gets the focus, so those times are counted.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = WakingApplication::class, sdk = [35], qualifiers = "w360dp-h900dp-mdpi")
class KeyboardAwayTest {
    private val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
    private val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, fake.lyrics, fake.playback,
        fake.downloads, fake.settings, fake.comments, fake.local, fake.sources)

    private fun check(touch: Boolean) {
        ReflectionHelpers.callStaticMethod<Unit>(ShadowWindowManagerGlobal::class.java, "setInTouchMode", ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, touch))
        var gained = 0; var has = false
        onScreen(b, {
            val away = rememberHideKeyboard()
            var text by remember { mutableStateOf("field") }
            Column { BasicTextField(text, { text = it }, Modifier.onFocusChanged { if (it.isFocused && !has) gained++; has = it.isFocused }); BasicText("away", Modifier.tap { away() }) }
        }) {
            val field = nodes().first { it.config.getOrNull(SemanticsProperties.EditableText) != null }
            assertEquals(touch, view.isInTouchMode)
            field.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!.invoke(); pass(300)
            assertEquals("it comes with the field", 1, gained)
            press("away"); pass(600)
            assertEquals("and stays away", 1, gained)
            assertEquals("the field is left where that is for good", !touch, has)
        }
    }
    @Test fun withTouches() = check(true)
    @Test fun withKeys() = check(false)
}
