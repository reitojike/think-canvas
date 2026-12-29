package com.thinkcanvas.data

import android.content.Context

/** 合成ボードIDを再利用する独立fixtureは、前のテストのUI状態を引き継がない。 */
fun resetFixtureViewports(context: Context) {
    val settings = context.getSharedPreferences("thinkcanvas.settings", Context.MODE_PRIVATE)
    val edit = settings.edit()
    settings.all.keys.filter { it.startsWith("viewport.") }.forEach { edit.remove(it) }
    check(edit.commit())
}

/** 画面テストの開始対象を明示し、前のテストの最終閲覧状態に依存しない。 */
fun showBoardOneAtStartup(context: Context) {
    resetFixtureViewports(context)
    check(context.getSharedPreferences("thinkcanvas.settings", Context.MODE_PRIVATE).edit()
        .putBoolean("initialized", true)
        .putBoolean("guideDismissed", true)
        .putLong("lastOpenedBoardId", 1)
        .commit())
}
