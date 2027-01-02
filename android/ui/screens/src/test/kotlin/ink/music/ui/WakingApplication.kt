package ink.music.ui

import android.app.Application
import android.view.Choreographer
import androidx.compose.ui.platform.AndroidUiDispatcher
import java.lang.reflect.Method
import kotlin.coroutines.ContinuationInterceptor
import org.robolectric.TestLifecycleApplication

/**
 * For tests that touch the screen and look at what changes: `@Config(application = WakingApplication::class)`.
 * Compose asks for its frames in one place for the whole process. If a test ends while a frame is still asked for,
 * Robolectric throws the request away, Compose goes on waiting for it, and nothing changes on the screen in the next
 * test. So the frame that never came is given before the test starts. (Not for the pictures of whole screens: taking
 * one waits until nothing moves, which never happens while music plays.)
 */
class WakingApplication : Application(), TestLifecycleApplication {
    override fun beforeTest(method: Method) {
        val compose = AndroidUiDispatcher.Main[ContinuationInterceptor]!!
        val frame = compose.javaClass.getDeclaredField("dispatchCallback").apply { isAccessible = true }.get(compose)
        (frame as Choreographer.FrameCallback).doFrame(System.nanoTime())
    }
    override fun prepareTest(test: Any) = Unit
    override fun afterTest(method: Method) = Unit
}
