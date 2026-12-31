package ink.music.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusRequesterModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.requestFocus
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import ink.music.core.contract.PlaybackController
import ink.music.core.model.PlaybackState
import ink.music.ui.theme.InkPress
import ink.music.ui.theme.LocalPageLoads
import ink.music.ui.theme.awaitEntered

// ---------- 电视: seen from across the room, worked with a remote. Keyboards on phones and tablets use the same keys. ----------

/** On a television: the wide layout with room at the screen's edges and no keys that only a finger needs. */
val LocalTv = staticCompositionLocalOf { false }

/** Whether a switch for trying things out was set to 1 with `setprop`. */
internal fun switched(name: String) = runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) == "1" }.getOrDefault(false)

/** `setprop debug.ink.tv 1` shows the television's layout on another device. */
fun isTv(context: Context): Boolean =
    (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        switched("debug.ink.tv")

/**
 * The groups of keys on screen, the one in use last: the page, a sheet over it. A group that opens takes the choice; one
 * that goes gives it back to the group under it, to the key that opened it.
 */
@Stable
internal class KeyGroups {
    private val open = mutableStateListOf<KeyGroup>()
    val top get() = open.lastOrNull()
    /** Whether anything on screen has the focus (a field being typed in too). */
    var any by mutableStateOf(false)
    /** Where each page was left (window px), for coming back to it. */
    val left = HashMap<String, Rect>()
    fun add(g: KeyGroup) { if (g !in open) open += g }
    fun remove(g: KeyGroup) { open -= g }
}

/** [over]: a sheet, lying over the pages. */
internal class KeyGroup(val over: Boolean) {
    private val places = LinkedHashSet<KeyPlaceNode>()
    private var last: KeyPlaceNode? = null
    var chosen by mutableStateOf(false)
    /** Where the key was that is, or was, chosen. */
    var at: Rect? = null; private set

    fun add(k: KeyPlaceNode) { places += k }
    fun remove(k: KeyPlaceNode) { places -= k; if (last === k) last = null }
    fun chose(k: KeyPlaceNode) { last = k; note() }
    fun note() { last?.bounds()?.let { at = it } }

    // a sheet's own pages (更多 › 播放速度): the key that opened one, from the sheet's corner, as sheets differ in height
    var corner = Offset.Zero
    private var opener: Rect? = null
    private var pressed = 0L
    fun press() { note(); opener = at?.translate(-corner); pressed = SystemClock.uptimeMillis() }
    /** Where to go on when the key in use is gone: near it if it was pressed just now, else (a way back) to the one that led there. */
    fun next(): Rect? = if (!over || SystemClock.uptimeMillis() - pressed < 1_500) at else opener?.translate(corner)

    /** Chooses the key at [back], the nearest to it with [near]; with neither, the one the page begins with. */
    fun choose(back: Rect?, near: Boolean): Boolean {
        val seen = places.mapNotNull { k -> k.bounds()?.takeIf { it.width > 1f && it.height > 1f }?.let { k to it } }
        fun off(r: Rect) = (r.topLeft - back!!.topLeft).getDistance()
        val order = if (back != null) seen.sortedBy { off(it.second) }.let { l -> if (near) l else l.filter { off(it.second) < 8f } }
            else seen.sortedWith(compareBy({ !it.first.begins }, { it.second.top }, { it.second.left }))
        return order.any { it.first.requestFocus() }
    }
}

internal val LocalKeyGroups = staticCompositionLocalOf { KeyGroups() }
internal val LocalKeyGroup = staticCompositionLocalOf<KeyGroup?> { null }

/** A tappable as its [KeyGroup] knows it ([tap] and its kin): where it is, and how to choose it. */
internal data class KeyPlace(val begins: Boolean = false) : ModifierNodeElement<KeyPlaceNode>() {
    override fun create() = KeyPlaceNode(begins)
    override fun update(node: KeyPlaceNode) { node.begins = begins }
}

internal class KeyPlaceNode(var begins: Boolean) : Modifier.Node(), FocusRequesterModifierNode, FocusEventModifierNode, CompositionLocalConsumerModifierNode {
    private var group: KeyGroup? = null
    override fun onAttach() { group = currentValueOf(LocalKeyGroup)?.also { it.add(this) } }
    override fun onDetach() { group?.remove(this); group = null }
    override fun onFocusEvent(focusState: FocusState) { if (focusState.isFocused) group?.chose(this) }
    fun bounds(): Rect? = if (!isAttached) null else requireLayoutCoordinates().takeIf { it.isAttached }?.boundsInWindow()
}

/**
 * A page or a sheet ([over]) as one group of keys. With a remote or a keyboard, the key to go on from is chosen as it
 * opens ([active]), or once its content has come; coming back finds the key it was left on ([id]: a page's name, kept
 * while the page is under others). Keys do not lead out of a sheet into the page under it. With a finger nothing of
 * this happens.
 */
@Composable
internal fun Keys(active: Boolean, id: String? = null, over: Boolean = false, content: @Composable () -> Unit) {
    val groups = LocalKeyGroups.current
    val group = remember { KeyGroup(over) }
    val on by rememberUpdatedState(active)
    val byKeys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    DisposableEffect(active) {
        if (active) groups.add(group)
        onDispose { groups.remove(group); if (id != null) group.at?.let { groups.left[id] = it } }
    }
    val mine = groups.top === group
    val loads = LocalPageLoads.current
    LaunchedEffect(mine, byKeys) {
        if (!mine || !byKeys) return@LaunchedEffect
        // (a page still loading has no keys yet: about two seconds, unless a key is pressed meanwhile)
        val back = group.at ?: id?.let { groups.left[it] }
        if (id != null) loads.awaitEntered()
        repeat(120) { n -> withFrameNanos { }; if (group.chosen || group.choose(back, near = n > 45)) return@LaunchedEffect }
    }
    // the key in use went away with what it belonged to (a day's songs, a deleted row, a sheet's own page): on to the nearest one
    val held = if (over) group.chosen else groups.any
    LaunchedEffect(mine, byKeys, held) {
        if (!mine || !byKeys || held || group.at == null) return@LaunchedEffect
        repeat(6) { withFrameNanos { } }
        if (id != null) loads.awaitEntered()
        val next = group.next()
        // (chosen for good only if it stays: what goes away as this happens may take the new choice with it)
        var stays = 0
        repeat(240) {
            if (if (over) group.chosen else groups.any) { if (++stays > 10) return@LaunchedEffect } else { stays = 0; group.choose(next, near = true) }
            withFrameNanos { }
        }
    }
    Box(Modifier
        .onGloballyPositioned { group.corner = it.positionInWindow() }
        .onPreviewKeyEvent {      // where the key is now, before what it does takes the page away
            if (it.key == Key.DirectionCenter || it.key == Key.Enter || it.key == Key.NumPadEnter || it.key == Key.Menu) group.press() else group.note()
            false
        }
        .onFocusChanged { group.chosen = it.hasFocus }
        .focusProperties { onExit = { if (over && on) cancelFocusChange() } }
        .focusGroup(), propagateMinConstraints = true) {
        CompositionLocalProvider(LocalKeyGroup provides group, content = content)
    }
}

/** The pages under the sheets: while one is open, the system gives the focus to none of their keys (as it does when a chosen key goes away). */
internal fun Modifier.underSheets(groups: KeyGroups): Modifier =
    focusProperties { onEnter = { if (groups.top?.over == true) cancelFocusChange() } }.focusGroup()

/**
 * A column of the wide layout (the rail, the page, the player): up and down stay in it, left and right lead to the next.
 * Coming in, the choice goes to [first] when there is one.
 */
internal fun Modifier.pane(first: FocusRequester? = null): Modifier = focusProperties {
    onExit = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange() }
    if (first != null) onEnter = { first.requestFocus() }
}.focusGroup()

/** Room for the part of the picture that some televisions cut off at the edges. */
@Composable
internal fun Modifier.tvEdges(): Modifier = if (LocalTv.current) padding(horizontal = 28.dp, vertical = 16.dp) else this

@Composable
internal fun hasMicrophone(): Boolean { val c = LocalContext.current; return remember { c.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) } }

/** Left out while keys are used: what a remote's own key does (返回), or lines that would take a hundred presses to pass. */
@Composable
internal fun Modifier.fingerOnly(): Modifier {
    val byKeys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    return focusProperties { canFocus = !byKeys }
}

/** Takes the taps that miss its keys, and is no key itself. */
internal fun Modifier.still(): Modifier = pointerInput(Unit) { detectTapGestures { } }

/** The remote's menu key (and a keyboard's) does what holding the key down does. */
internal fun Modifier.menuKey(onMenu: () -> Unit): Modifier = onKeyEvent { e ->
    if (e.key != Key.Menu) return@onKeyEvent false
    if (e.type == KeyEventType.KeyUp) onMenu()
    true
}

/** A row whose × ([onRemove]) the arrows do not reach: with a remote, the menu key or the middle key held does it. A finger has the × itself. */
@Composable
internal fun Modifier.tapRemove(onRemove: () -> Unit, onClick: () -> Unit): Modifier =
    if (LocalInputModeManager.current.inputMode == InputMode.Keyboard) tapHold(onClick, onRemove) else tap(onClick)

/** A bar worked with left and right; [onOk]: the middle key. Held down, it goes further with each step. */
@Composable
internal fun Modifier.barKeys(onOk: () -> Unit = {}, onStep: (Int) -> Unit): Modifier {
    if (LocalInputModeManager.current.inputMode != InputMode.Keyboard) return this
    val source = remember { MutableInteractionSource() }
    val step by rememberUpdatedState(onStep); val ok by rememberUpdatedState(onOk)
    return this.onKeyEvent { e ->
        val by = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> 0; else -> return@onKeyEvent false }
        if (e.type == KeyEventType.KeyDown) {
            val n = e.nativeKeyEvent.repeatCount
            if (by != 0) step(by * (1 + n / 8).coerceAtMost(4)) else if (n == 0) ok()
        }
        true
    }.then(KeyPlace()).focusable(interactionSource = source).indication(source, InkPress)
}

/** A field of squares worked with the four arrows. [onMove] tells whether there was a square to go to; at its edge the choice leaves the field. */
@Composable
internal fun Modifier.boxKeys(onMove: (Int, Int) -> Boolean): Modifier {
    if (LocalInputModeManager.current.inputMode != InputMode.Keyboard) return this
    val source = remember { MutableInteractionSource() }
    val move by rememberUpdatedState(onMove)
    return this.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) { Key.DirectionLeft -> move(-1, 0); Key.DirectionRight -> move(1, 0); Key.DirectionUp -> move(0, -1); Key.DirectionDown -> move(0, 1); else -> false }
    }.then(KeyPlace()).focusable(interactionSource = source).indication(source, InkPress)
}

/** Seeking with the remote: ten seconds a press. */
@Composable
internal fun Modifier.seekKeys(playback: PlaybackController, st: PlaybackState, position: () -> Long): Modifier =
    barKeys(onOk = { playback.toggle() }) { playback.seekTo((position() + it * 10_000L).coerceIn(0, st.durationMs)) }
