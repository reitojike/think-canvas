package com.thinkcanvas.canvas

import android.content.Context
import android.view.ViewConfiguration
import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed as isPointerCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlin.math.pow
import android.view.KeyEvent as AndroidKeyEvent

/** 矢印キーと支援技術の移動操作が共有する1回分の移動量（世界座標）。 */
const val NUDGE_STEP = 16f

/** マウスホイール1目盛りあたりの倍率変化。倍率は zoomAt の 15～300% に収まる。 */
const val WHEEL_ZOOM_STEP = 1.1f

/** ハードウェアキーボードから既存のキャンバス操作への割り当て（Spec001 / 004 / 007）。 */
sealed interface CanvasKeyCommand {
    data object Undo : CanvasKeyCommand
    data object Redo : CanvasKeyCommand
    data object OpenSearch : CanvasKeyCommand
    data object Back : CanvasKeyCommand
    data class Nudge(val dx: Float, val dy: Float) : CanvasKeyCommand
    /** 選択全体を、長押しメニューと支援技術の「削除」と同じ経路で削除する（確認なし、Undo で戻す）。 */
    data object DeleteSelection : CanvasKeyCommand
}

/** 押下時の修飾キー。 */
data class CanvasKeyModifiers(
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
)

/**
 * キーを押したときのキャンバス側の状態。
 *
 * @property textInputActive 文字・囲み名・代替テキストの入力欄または検索欄が開いている。
 * @property canvasFocused キャンバス自身が入力フォーカスを持つ（ボタンなどの子要素ではない）。
 * @property hasSelection 選択中の要素がある。
 */
data class CanvasKeyContext(
    val textInputActive: Boolean,
    val canvasFocused: Boolean,
    val hasSelection: Boolean,
)

/** 押下されたキーを既存操作へ割り当てる。割り当てがない、または入力欄が優先される場合は null。 */
fun canvasKeyCommand(keyCode: Int, modifiers: CanvasKeyModifiers, context: CanvasKeyContext): CanvasKeyCommand? =
    when {
        // 入力欄自身のキー処理（文字の取り消し、カーソル移動、Esc による IME の終了など）を優先する。
        context.textInputActive || modifiers.alt || modifiers.meta -> null
        modifiers.ctrl -> controlCommand(keyCode, modifiers.shift)
        modifiers.shift -> null
        keyCode == AndroidKeyEvent.KEYCODE_ESCAPE -> CanvasKeyCommand.Back
        // 選択への操作（矢印・Delete）は、キャンバス自身にフォーカスがある間だけ受ける。
        // 子要素にフォーカスがある間の矢印キーはフォーカス移動に残し、削除も行わない。
        context.canvasFocused && context.hasSelection -> selectionCommand(keyCode)
        else -> null
    }

private fun selectionCommand(keyCode: Int): CanvasKeyCommand? = when (keyCode) {
    // Android は PC キーボードの Backspace を KEYCODE_DEL、Delete を KEYCODE_FORWARD_DEL として届ける。
    AndroidKeyEvent.KEYCODE_DEL, AndroidKeyEvent.KEYCODE_FORWARD_DEL -> CanvasKeyCommand.DeleteSelection
    else -> nudgeCommand(keyCode)
}

private fun controlCommand(keyCode: Int, shift: Boolean): CanvasKeyCommand? = when (keyCode) {
    AndroidKeyEvent.KEYCODE_Z -> if (shift) CanvasKeyCommand.Redo else CanvasKeyCommand.Undo
    AndroidKeyEvent.KEYCODE_F -> if (shift) null else CanvasKeyCommand.OpenSearch
    else -> null
}

private fun nudgeCommand(keyCode: Int): CanvasKeyCommand? = when (keyCode) {
    AndroidKeyEvent.KEYCODE_DPAD_UP -> CanvasKeyCommand.Nudge(0f, -NUDGE_STEP)
    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> CanvasKeyCommand.Nudge(0f, NUDGE_STEP)
    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> CanvasKeyCommand.Nudge(-NUDGE_STEP, 0f)
    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> CanvasKeyCommand.Nudge(NUDGE_STEP, 0f)
    else -> null
}

/**
 * マウスホイール1回分の入力。
 *
 * @property x ポインターの画面座標。
 * @property y ポインターの画面座標。
 * @property scrollX Compose の scrollDelta.x（右方向が正、目盛り単位）。
 * @property scrollY Compose の scrollDelta.y（下方向が正、目盛り単位）。
 * @property ctrl Ctrl を押しながらの回転。
 */
data class WheelInput(val x: Float, val y: Float, val scrollX: Float, val scrollY: Float, val ctrl: Boolean)

/**
 * ホイールの回転を表示領域へ反映する。要素の世界座標は変更しない。
 *
 * 修飾キーなしは表示領域のパン（回転方向へ内容を送る）、Ctrl ありはポインター位置を基準にしたズームとする。
 * [pixelsPerScrollX] / [pixelsPerScrollY] は Android の ViewConfiguration が示す1目盛りあたりの移動量。
 */
fun Viewport.wheel(input: WheelInput, pixelsPerScrollX: Float, pixelsPerScrollY: Float): Viewport = when {
    !input.ctrl -> pan(-input.scrollX * pixelsPerScrollX, -input.scrollY * pixelsPerScrollY)
    input.scrollY == 0f -> this
    else -> zoomAt(input.x, input.y, WHEEL_ZOOM_STEP.pow(-input.scrollY))
}

/**
 * キーを押してから離すまでを1回の押下として扱う（FR-016 の「1 回の押下を 1 つの Undo 単位」）。
 *
 * 押し続けたときのリピートの KeyDown（repeatCount > 0）ではコマンドを再実行せず、処理済みの押下なら
 * 離すまで消費だけする。離す操作も消費し、system の代替キー（Esc → Back）を重ねない。
 */
class CanvasKeyPresses {
    private val consumedKeys = mutableSetOf<Int>()

    /** KeyDown を受ける。最初の押下で [resolve] が割り当てを返したときだけ [run] を呼ぶ。消費したら true。 */
    fun down(code: Int, repeatCount: Int, resolve: () -> CanvasKeyCommand?, run: (CanvasKeyCommand) -> Unit): Boolean {
        if (repeatCount > 0) return code in consumedKeys
        // 離す操作を受け取れなかった前回の押下（フォーカス移動など）は、新しい押下で置き換える。
        consumedKeys.remove(code)
        val command = resolve()
        if (command != null) {
            consumedKeys.add(code)
            run(command)
        }
        return command != null
    }

    /** KeyUp を受ける。処理済みの押下に対応する離す操作なら消費する。 */
    fun up(code: Int): Boolean = consumedKeys.remove(code)
}

/**
 * ホイールの回転を、書き込み先と同じ視点状態の現在値へ累積し、連続した回転を視点履歴の一段階にまとめる。
 *
 * 1回分の回転が視点履歴の近似一致の閾値より小さくても、回転の開始点を保持し、開始点からの累積変位で
 * 履歴を判定する。ほかの経路で視点が変わったら、次の回転を新しい区間の開始とする。
 */
class WheelViewportNavigation {
    private var history: ViewportHistory? = null
    private var origin: ViewportFocus? = null
    private var applied: Viewport? = null

    fun apply(history: ViewportHistory, transform: (Viewport) -> Viewport) {
        val current = history.viewportState.value
        if (history !== this.history || current != applied || origin == null) {
            this.history = history
            origin = history.focus()
        }
        val next = transform(current)
        history.viewportState.value = next
        applied = next
        history.record(origin, this)
    }
}

/**
 * キャンバスがハードウェアキーボードとホイールを受けるための状態。CanvasScreen の本体を増やさないよう、
 * フォーカスと押下中のキーの記録をここに置く。
 */
@Stable
class CanvasHardwareInput(context: Context) {
    val focusRequester = FocusRequester()
    var canvasFocused by mutableStateOf(false)
    val wheelNavigation = WheelViewportNavigation()
    private val configuration = ViewConfiguration.get(context)
    val pixelsPerScrollX: Float get() = configuration.scaledHorizontalScrollFactor
    val pixelsPerScrollY: Float get() = configuration.scaledVerticalScrollFactor
    private val presses = CanvasKeyPresses()

    /** 割り当てがあるキーの最初の押下で [run] を呼ぶ。処理した押下のリピートと離す操作は消費だけする。 */
    fun dispatch(event: KeyEvent, context: CanvasKeyContext, run: (CanvasKeyCommand) -> Unit): Boolean {
        val code = event.key.nativeKeyCode
        return when (event.type) {
            KeyEventType.KeyDown -> presses.down(code, event.nativeKeyEvent.repeatCount, {
                canvasKeyCommand(code, CanvasKeyModifiers(event.isCtrlPressed, event.isShiftPressed,
                    event.isAltPressed, event.isMetaPressed), context)
            }, run)
            KeyEventType.KeyUp -> presses.up(code)
            else -> false
        }
    }
}

/** 入力欄が閉じたときと選択が変わったときに、キャンバスへフォーカスを戻す。 */
@Composable
fun rememberCanvasHardwareInput(textInputActive: Boolean, selection: Any): CanvasHardwareInput {
    val context = LocalContext.current
    val input = remember(context) { CanvasHardwareInput(context) }
    LaunchedEffect(textInputActive, selection) {
        if (!textInputActive) input.focusRequester.requestFocus()
    }
    return input
}

/** キャンバスが受ける system Back、キー、ホイールの入力。一つの処理関数で既存操作へ振り分ける。 */
sealed interface CanvasInput {
    data object SystemBack : CanvasInput
    data class Key(val event: KeyEvent) : CanvasInput
    data class Wheel(val wheel: WheelInput) : CanvasInput
}

/**
 * キャンバスのキー操作とホイール操作を受ける。[handle] が true を返した入力だけを消費し、
 * 子要素が先に消費した回転には反応しない。
 */
fun Modifier.canvasHardwareInput(
    input: CanvasHardwareInput,
    pointerKey: Any?,
    handle: (CanvasInput) -> Boolean,
): Modifier = onFocusChanged { input.canvasFocused = it.isFocused }
    .onKeyEvent { handle(CanvasInput.Key(it)) }
    .focusRequester(input.focusRequester).focusable()
    .pointerInput(pointerKey) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull()?.takeIf {
                    event.type == PointerEventType.Scroll && !it.isConsumed
                } ?: continue
                val wheel = WheelInput(change.position.x, change.position.y, change.scrollDelta.x,
                    change.scrollDelta.y, event.keyboardModifiers.isPointerCtrlPressed)
                if (handle(CanvasInput.Wheel(wheel))) change.consume()
            }
        }
    }
