package com.thinkcanvas.macrobenchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test

/** PrepareLargeBoardTest と同じ boardSize（非 Ink 要素数と線数）を指定して段階ごとに実行する。 */
class LargeBoardBenchmark {
    @get:Rule
    val benchmark = MacrobenchmarkRule()

    private val ui = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val size = requireNotNull(InstrumentationRegistry.getArguments().getString("boardSize")).toInt()
        .also { require(it in listOf(100, 1_000, 5_000)) }
    private val label = "e${size}_ink$size"

    @Test
    fun coldStartupNone() = coldStartup(CompilationMode.None())

    @Test
    fun coldStartupPartial() = coldStartup(warmedUp())

    private fun coldStartup(mode: CompilationMode) = benchmark.measureRepeated(
        packageName = TARGET,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
        awaitBoard()
    }

    @Test
    fun scrollBoardList() = benchmark.measureRepeated(
        packageName = TARGET,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = warmedUp(),
        iterations = 5,
        setupBlock = {
            killProcess()
            startActivityAndWait()
            awaitBoard()
            checkNotNull(ui.findObject(By.desc("ボード一覧を開く"))).click()
            check(ui.wait(Until.hasObject(By.descStartsWith("$label、")), TIMEOUT))
            ui.waitForIdle()
        },
    ) {
        val x = ui.displayWidth / 2
        val height = ui.displayHeight
        check(ui.swipe(x, height * 4 / 5, x, height / 5, 40))
        check(ui.wait(Until.gone(By.descStartsWith("$label、")), TIMEOUT))
        ui.waitForIdle()
    }

    @Test
    fun panCanvas() = benchmark.measureRepeated(
        packageName = TARGET,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = warmedUp(),
        iterations = 5,
        setupBlock = {
            killProcess()
            startActivityAndWait()
            awaitBoard()
            ui.waitForIdle()
        },
    ) {
        val width = ui.displayWidth
        val y = ui.displayHeight / 2
        check(ui.swipe(width * 3 / 4, y, width / 4, y, 60))
        ui.waitForIdle()
    }

    private fun awaitBoard() {
        check(ui.wait(Until.hasObject(By.text("‹ $label")), TIMEOUT)) { "対象ボード未表示: $label" }
        check(ui.wait(Until.hasObject(By.desc("キャンバス")), TIMEOUT))
    }

    private fun warmedUp() = CompilationMode.Partial(
        baselineProfileMode = BaselineProfileMode.Disable,
        warmupIterations = 3,
    )

    private companion object {
        const val TARGET = "com.thinkcanvas.internal.benchmark"
        const val TIMEOUT = 30_000L
    }
}
