package ink.music.core.testing

import ink.music.core.contract.AppUpdates
import ink.music.core.contract.NewVersion
import ink.music.core.contract.UpdateStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/** A new version is found when asked for, never on its own. */
class FakeUpdates : AppUpdates {
    override val found = MutableStateFlow<NewVersion?>(null)
    override val status = MutableStateFlow(UpdateStatus.NONE)
    override val auto = MutableStateFlow(true)
    override fun setAuto(on: Boolean) { auto.value = on }
    override fun opened(): NewVersion? = null
    override fun shown(new: NewVersion) = Unit
    override suspend fun check() {
        status.value = UpdateStatus.CHECKING
        delay(900)
        found.value = NewVersion("9.9.9", "https://github.com/AconHol/MonariaUI/releases/latest", "https://github.com/AconHol/MonariaUI/releases/latest")
        status.value = UpdateStatus.NONE
    }
}
