package ink.music.playback.usb

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import ink.music.core.contract.SettingsRepository
import ink.music.core.contract.UsbExclusiveOutput
import ink.music.core.contract.UsbOutputState
import ink.music.core.contract.UsbOutputState.Stage
import ink.music.playback.usb.qiny.UsbExclusiveDac
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A DAC that may be used: which one it is, and how to open it. Plugged in again it is another. */
internal class UsbTarget(val key: String, val open: () -> UsbDac?)

/** Which USB DAC there is and whether it may be used; [UsbRoute] plays on it. Main thread. */
@Singleton
class UsbExclusive @Inject constructor(@ApplicationContext private val context: Context, settings: SettingsRepository) : UsbExclusiveOutput {
    override val state = MutableStateFlow(UsbOutputState())
    /** The DAC to play on. */
    internal val target = MutableStateFlow<UsbTarget?>(null)
    private var device: UsbDevice? = null
    internal var on = false
        private set
    private val manager: UsbManager? = context.getSystemService(UsbManager::class.java)
    private val permission = "${context.packageName}.USB_PERMISSION"

    init {
        MainScope().launch { settings.settings.map { it.usbExclusive }.distinctUntilChanged().collect(::turn) }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = look()
    }

    private fun turn(now: Boolean) {
        if (now == on) return
        on = now
        // Plugging a DAC in opens the app only for those who use this; it also gives the permission to stay.
        val door = ComponentName(context, UsbAttachedActivity::class.java)
        runCatching {
            context.packageManager.setComponentEnabledSetting(door,
                if (now) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
        }
        if (now) {
            val events = IntentFilter(permission).apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, events, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") context.registerReceiver(receiver, events)
        } else context.unregisterReceiver(receiver)
        look()
    }

    private fun attached(): List<UsbDevice> = manager?.let(UsbExclusiveDac::attached).orEmpty()

    /** What is plugged in now. */
    internal fun look() {
        val manager = manager ?: return
        val there = if (on) attached() else emptyList()
        val allowed = there.firstOrNull { it == device && manager.hasPermission(it) } ?: there.firstOrNull(manager::hasPermission)
        if (allowed != null && allowed == device) return
        device = allowed
        val shown = allowed ?: there.firstOrNull()
        state.value = UsbOutputState(when { shown == null -> Stage.ABSENT; allowed == null -> Stage.NEEDS_PERMISSION; else -> Stage.READY },
            shown?.let(UsbExclusiveDac::nameOf).orEmpty())
        target.value = allowed?.let { UsbTarget("${it.vendorId}:${it.productId}") { UsbExclusiveDac.open(manager, it) } }
    }

    override fun askPermission() {
        val manager = manager ?: return
        val there = attached()
        if (there.any(manager::hasPermission)) {
            if (state.value.stage == Stage.FAILED) device = null   // once more
            look()
            return
        }
        val answer = PendingIntent.getBroadcast(context, 0, Intent(permission).setPackage(context.packageName),
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        there.firstOrNull()?.let { manager.requestPermission(it, answer) }
    }

    internal fun active(bits: Int, rate: Int) { state.value = state.value.copy(stage = Stage.ACTIVE, bits = bits, rate = rate) }
    internal fun rest() { if (state.value.stage == Stage.ACTIVE) state.value = state.value.copy(stage = Stage.READY) }
    internal fun failed() { if (device != null) state.value = state.value.copy(stage = Stage.FAILED) }
}

/** The system opens this when a DAC is plugged in, with the permission to use it. Nothing is shown. */
class UsbAttachedActivity : Activity() {
    @EntryPoint @InstallIn(SingletonComponent::class)
    internal interface Parts { fun exclusive(): UsbExclusive }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EntryPointAccessors.fromApplication(applicationContext, Parts::class.java).exclusive().look()
        finish()
    }
}
