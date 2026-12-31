package com.thinkcanvas.data

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.thinkcanvas.canvas.BoardSnapshot
import com.thinkcanvas.image.ImageAssetStore
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class PrepareLargeBoardTest {
    @Test
    fun prepare() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.thinkcanvas.internal.benchmark")
        val size = requireNotNull(InstrumentationRegistry.getArguments().getString("boardSize")).toInt()
        require(size in listOf(100, 1_000, 5_000))
        val spec = LargeBoardSpec(size, size)
        val snapshot = LargeBoardGenerator.snapshot(spec)
        val database = CanvasDatabase.open(context)
        try {
            val dao = database.canvasDao()
            check(dao.boards().isEmpty()) { "計測専用 APK のデータを初期化してください" }
            val assets = ImageAssetStore(File(context.filesDir, "image-assets"))
            // 生成器と同じ元寸法の単色 PNG を寸法ごとに一度だけ作る。
            snapshot.images.groupBy { it.intrinsicWidth to it.intrinsicHeight }.forEach { (dimensions, images) ->
                val bitmap = Bitmap.createBitmap(dimensions.first, dimensions.second, Bitmap.Config.RGB_565)
                val bytes = ByteArrayOutputStream()
                try {
                    bitmap.eraseColor(0xff408080.toInt())
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                } finally {
                    bitmap.recycle()
                }
                val png = bytes.toByteArray()
                images.forEach { assets.import(png.inputStream(), it.assetId) }
            }
            // 2列の一覧を十分にスクロールできるよう、同じ負荷の小ボードを39枚先に置く。
            repeat(39) { index ->
                val text = snapshot.texts.first().copy(id = "preview-$index")
                dao.createBoardWithSnapshot("Preview $index", BoardSnapshot(texts = listOf(text)))
            }
            // rows() の JVM 用近似 BLOB を避け、端末の Ink codec で保存する。
            dao.createBoardWithSnapshot(spec.label, snapshot)
        } finally {
            database.close()
        }
        val restored = checkNotNull(CanvasStore.get(context).restore())
        check(restored.details.name == spec.label)
        with(restored.snapshot) {
            check(texts.size + shapes.size + arrows.size + images.size == size)
            check(ink.sumOf { it.strokes.size } == size)
        }
    }
}
