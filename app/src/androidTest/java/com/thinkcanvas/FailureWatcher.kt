package com.thinkcanvas

import android.os.Process
import android.util.Log
import androidx.test.filters.FlakyTest
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.canvas.ImeTestObservation
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File
import java.util.concurrent.TimeUnit

/** JUnit はメソッドごとにテストと Rule を生成する。Scenario 終了後も最後の値だけを参照する。 */
class FailureWatcher : TestWatcher() {
    private var enabled = false
    private var latest: ImeTestObservation? = null

    override fun apply(base: Statement, description: Description): Statement {
        if (description.getAnnotation(FlakyTest::class.java) != null) return base
        enabled = true
        return super.apply(base, description)
    }

    internal fun record(snapshot: ImeTestObservation) {
        if (enabled) latest = snapshot
    }

    override fun failed(e: Throwable, description: Description) {
        runCatching {
            val ime = latest?.let {
                "activeFocusView=${it.view?.takeIf { _ -> it.active == true }}, ${it.diagnostics}"
            } ?: "ImeTestReadiness.observe() 未観測"
            val logs = runCatching { logcat() }.getOrElse { "取得失敗: ${it.javaClass.simpleName}" }
            val message = "${description.displayName}: $ime\nlogcat:\n$logs"
            // Runner が XML に渡す元の失敗のスタックトレースにも残す。
            e.addSuppressed(IllegalStateException(message).apply { stackTrace = emptyArray() })
            Log.e("FailureWatcher", message)
        }
    }

    private fun logcat(): String {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        // パイプの満杯で終了待ちが詰まらないよう、一時ファイルに退避する。
        val file = File.createTempFile("failure-logcat", ".txt", cache)
        try {
            val process = ProcessBuilder("logcat", "-d", "-t", "40", "--pid=${Process.myPid()}", "-v", "brief")
                .redirectOutput(file).redirectErrorStream(true).start()
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) return "取得時間超過"
                return file.readText().takeLast(3000).ifBlank { "該当ログなし (exit=${process.exitValue()})" }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally {
            file.delete()
        }
    }
}
