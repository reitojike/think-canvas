package com.thinkcanvas.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.thinkcanvas.canvas.ImageElement
import com.thinkcanvas.data.BoardRow
import com.thinkcanvas.data.CanvasDatabase
import com.thinkcanvas.data.CanvasStore
import com.thinkcanvas.data.ImageElementRow
import com.thinkcanvas.data.showBoardOneAtStartup
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking

internal fun imageFixture(context: Context): File {
    val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
    for (y in 0 until 40) for (x in 0 until 80) bitmap.setPixel(x, y,
        when { x < 40 && y < 20 -> Color.TRANSPARENT; x >= 40 && y < 20 -> Color.GREEN
            x < 40 -> Color.BLUE; else -> Color.RED })
    return File(context.cacheDir, "fixture-${UUID.randomUUID()}.png").also { file ->
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}

internal fun seedImage(context: Context, description: String = "テスト画像"): ImageElement = runBlocking {
    val source = imageFixture(context)
    val store = CanvasStore.get(context)
    try {
        store.importImage(Uri.fromFile(source)).await().use { imported ->
            val image = ImageElement(assetId = imported.asset.assetId, x = 200f, y = 300f,
                width = 200f, height = 100f, intrinsicWidth = 80, intrinsicHeight = 40, altText = description)
            val database = CanvasDatabase.open(context)
            try {
                val dao = database.canvasDao()
                if (dao.board(1) == null) dao.putBoard(BoardRow())
                dao.replaceAll(1, emptyList(), emptyList(), emptyList(), images = listOf(ImageElementRow.fromModel(1, image)))
            } finally { database.close() }
            // importImage は取り込みの完了を返した後に、同じ IO actor の操作の中で未参照画像の回収を続ける。
            // 回収は DB の参照を lock の外で読むため、この行の commit 前に読んだ回収が取り込みの pin を
            // 返した後に lock を取ると、取り込んだ画像を消す。pin を持ったまま actor を一巡させ、
            // commit 前に始まった回収を終わらせてから pin を返す（画像が既に無ければここで失敗する）。
            store.withImageAssets(setOf(image.assetId)) { }
            showBoardOneAtStartup(context)
            image
        }
    } finally { source.delete() }
}
