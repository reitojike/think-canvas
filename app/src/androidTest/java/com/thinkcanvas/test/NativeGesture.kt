package com.thinkcanvas.test

import android.app.Instrumentation
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue

/**
 * [Instrumentation]（[android.app.UiAutomation]）経由でネイティブ [MotionEvent] を組み立てて注入する共通ヘルパー。
 *
 * 時間と距離のしきい値は [ViewConfiguration] から取得する。イベント間隔など [ViewConfiguration] に
 * 対応物がない待機は、既存テストと等価な値を既定定数として明示する。
 */
class NativeGesture(
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation(),
) {
    /** ネイティブ入力注入の共通オプション。 */
    data class Options(
        val toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
        val canceled: Boolean = false,
        val eventIntervalMillis: Long = DEFAULT_EVENT_INTERVAL_MILLIS,
        val sync: Boolean = true,
        val flags: Int = 0,
    ) {
        init {
            require(eventIntervalMillis >= 0L) { "eventIntervalMillis must be non-negative" }
            require(flags and MotionEvent.FLAG_CANCELED == 0 || canceled) {
                "FLAG_CANCELED requires canceled = true"
            }
        }
    }

    /** 2 本指ピンチ操作の開始位置と終了位置。 */
    data class PinchPoints(
        val firstStart: Pair<Float, Float>,
        val secondStart: Pair<Float, Float>,
        val firstEnd: Pair<Float, Float>,
        val secondEnd: Pair<Float, Float>,
    ) {
        companion object {
            /** [center] を挟む水平方向のピンチ座標を作る。 */
            fun horizontal(
                center: Pair<Float, Float>,
                startSpread: Float,
                endSpread: Float,
            ): PinchPoints = PinchPoints(
                firstStart = (center.first - startSpread) to center.second,
                secondStart = (center.first + startSpread) to center.second,
                firstEnd = (center.first - endSpread) to center.second,
                secondEnd = (center.first + endSpread) to center.second,
            )
        }
    }

    private data class EventSpec(
        val downTime: Long,
        val eventTime: Long,
        val action: Int,
        val positions: List<Pair<Float, Float>>,
        val flags: Int = 0,
    )

    val longPressTimeoutMillis: Long
        get() = ViewConfiguration.getLongPressTimeout().toLong()

    val doubleTapTimeoutMillis: Long
        get() = ViewConfiguration.getDoubleTapTimeout().toLong()

    val tapTimeoutMillis: Long
        get() = ViewConfiguration.getTapTimeout().toLong()

    val touchSlop: Float
        get() = ViewConfiguration.get(instrumentation.targetContext).scaledTouchSlop.toFloat()

    val doubleTapSlop: Float
        get() = ViewConfiguration.get(instrumentation.targetContext).scaledDoubleTapSlop.toFloat()

    /** DOWN → [afterDown] → UP（または CANCEL）のタップを注入する。 */
    fun tap(
        position: Pair<Float, Float>,
        options: Options = Options(),
        afterDown: () -> Unit = {},
    ) {
        injectSinglePointer(
            down = position,
            steps = emptyList(),
            options = options,
            afterDown = afterDown,
            afterMoves = {},
        )
    }

    /**
     * DOWN → [afterDown] → 任意の [steps] の MOVE → [afterMoves] → UP（または CANCEL）を注入する。
     *
     * 既定の [afterDown] は [ViewConfiguration.getLongPressTimeout] を超える時間だけ待機する。
     * 呼び出し側が触覚フィードバック等で長押し成立を直接観測する場合は [afterDown] を渡して置き換える。
     */
    fun longPress(
        down: Pair<Float, Float>,
        steps: List<Pair<Float, Float>> = emptyList(),
        options: Options = Options(),
        afterDown: () -> Unit = { Thread.sleep(longPressTimeoutMillis + DEFAULT_LONG_PRESS_MARGIN_MILLIS) },
        afterMoves: () -> Unit = {},
    ) {
        injectSinglePointer(
            down = down,
            steps = steps,
            options = options,
            afterDown = afterDown,
            afterMoves = afterMoves,
        )
    }

    /** DOWN → [afterDown] → [steps] の MOVE → [afterMoves] → UP（または CANCEL）のドラッグを注入する。 */
    fun drag(
        down: Pair<Float, Float>,
        steps: List<Pair<Float, Float>>,
        options: Options = Options(),
        afterDown: () -> Unit = {},
        afterMoves: () -> Unit = {},
    ) {
        injectSinglePointer(
            down = down,
            steps = steps,
            options = options,
            afterDown = afterDown,
            afterMoves = afterMoves,
        )
    }

    /** 2 本指のピンチ操作（DOWN → POINTER_DOWN → MOVE → POINTER_UP → UP、または CANCEL）を注入する。 */
    fun pinch(
        points: PinchPoints,
        options: Options = Options(),
        afterDown: () -> Unit = {},
    ) {
        val downTime = SystemClock.uptimeMillis()
        var activePointers = listOf(points.firstStart)
        send(downTime, MotionEvent.ACTION_DOWN, activePointers, options)
        try {
            afterDown()
            activePointers = listOf(points.firstStart, points.secondStart)
            send(downTime, pointerAction(MotionEvent.ACTION_POINTER_DOWN, index = 1), activePointers, options)
            activePointers = listOf(points.firstEnd, points.secondEnd)
            send(downTime, MotionEvent.ACTION_MOVE, activePointers, options)
            if (options.canceled) {
                send(downTime, MotionEvent.ACTION_CANCEL, activePointers, options, options.flags)
            } else {
                send(downTime, pointerAction(MotionEvent.ACTION_POINTER_UP, index = 1), activePointers, options)
                activePointers = listOf(points.firstEnd)
                send(downTime, MotionEvent.ACTION_UP, activePointers, options, options.flags)
            }
        } catch (failure: Throwable) {
            cancelBestEffort(downTime, activePointers, options, failure)
            throw failure
        }
    }

    private fun injectSinglePointer(
        down: Pair<Float, Float>,
        steps: List<Pair<Float, Float>>,
        options: Options,
        afterDown: () -> Unit,
        afterMoves: () -> Unit,
    ) {
        val downTime = SystemClock.uptimeMillis()
        send(downTime, MotionEvent.ACTION_DOWN, listOf(down), options)
        var last = down
        try {
            afterDown()
            steps.forEach { step ->
                last = step
                send(downTime, MotionEvent.ACTION_MOVE, listOf(step), options)
            }
            afterMoves()
            val terminal = if (options.canceled) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
            send(downTime, terminal, listOf(last), options, options.flags)
        } catch (failure: Throwable) {
            cancelBestEffort(downTime, listOf(last), options, failure)
            throw failure
        }
    }

    private fun cancelBestEffort(
        downTime: Long,
        positions: List<Pair<Float, Float>>,
        options: Options,
        originalFailure: Throwable,
    ) {
        try {
            send(downTime, MotionEvent.ACTION_CANCEL, positions, options)
        } catch (cancelFailure: Throwable) {
            if (cancelFailure !== originalFailure) {
                originalFailure.addSuppressed(cancelFailure)
            }
        }
    }

    private fun send(
        downTime: Long,
        action: Int,
        positions: List<Pair<Float, Float>>,
        options: Options,
        flags: Int = 0,
    ) {
        val eventTime = if (action == MotionEvent.ACTION_DOWN) downTime else SystemClock.uptimeMillis()
        injectEvent(EventSpec(downTime, eventTime, action, positions, flags), options)
    }

    private fun injectEvent(spec: EventSpec, options: Options) {
        val properties = Array(spec.positions.size) { index ->
            MotionEvent.PointerProperties().apply {
                id = index
                toolType = options.toolType
            }
        }
        val coordinates = Array(spec.positions.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = spec.positions[index].first
                y = spec.positions[index].second
                pressure = 1f
                size = 1f
            }
        }
        val event = MotionEvent.obtain(
            spec.downTime,
            spec.eventTime,
            spec.action,
            spec.positions.size,
            properties,
            coordinates,
            0,
            0,
            1f,
            1f,
            0,
            0,
            sourceFor(options.toolType),
            spec.flags,
        )
        try {
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, options.sync))
        } finally {
            event.recycle()
        }
        if (options.eventIntervalMillis > 0L) {
            Thread.sleep(options.eventIntervalMillis)
        }
    }

    private fun sourceFor(toolType: Int): Int =
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS) {
            InputDevice.SOURCE_STYLUS
        } else {
            InputDevice.SOURCE_TOUCHSCREEN
        }

    private fun pointerAction(action: Int, index: Int): Int =
        action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    companion object {
        /** ViewConfiguration に対応物がない既定イベント間隔（現行 LongPressGestureTest の 35ms を維持）。 */
        const val DEFAULT_EVENT_INTERVAL_MILLIS: Long = 35L

        /** 既定の長押し待機で [ViewConfiguration.getLongPressTimeout] を確実に超えるための余裕時間。 */
        const val DEFAULT_LONG_PRESS_MARGIN_MILLIS: Long = 100L
    }
}
