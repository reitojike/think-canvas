package com.thinkcanvas.theme

import androidx.compose.ui.graphics.Color

/**
 * アプリ全体の色トークン。
 *
 * 色の値はこの定義だけに置く。Compose の描画は [Color] の値を、`android.graphics.Canvas` /
 * `Paint` と Jetpack Ink の描画は `*_ARGB` の Int を使う。両者は同じ ARGB 値から作る。
 */
object CanvasPalette {
    /** 紙面（画面・出力画像・領域名の下地）。 */
    const val PAPER_ARGB: Int = 0xFFFCFCFB.toInt()
    /** 墨（本文、線、ペン、主要な操作）。 */
    const val INK_ARGB: Int = 0xFF23211E.toInt()
    /** 朱（強調の文字、選択、マーカー系の基調）。 */
    const val VERMILION_ARGB: Int = 0xFFC54B32.toInt()
    /** 控えめな文字と画像の代替表示の線。 */
    const val MUTED_ARGB: Int = 0xFF8D8882.toInt()
    /** 補助の案内文。 */
    const val HINT_ARGB: Int = 0xFFB1ACA5.toInt()
    /** キャンバスの部品の輪郭。 */
    const val OUTLINE_ARGB: Int = 0xFFE8E6E2.toInt()
    /** ツールバーと補助ボタンの面。 */
    const val TOOLBAR_ARGB: Int = 0xFFF3F2EF.toInt()
    /** カードとプレビューの枠線。 */
    const val CARD_BORDER_ARGB: Int = 0xFFEEECE8.toInt()
    /** 画像を表示できないときの代替の面。 */
    const val IMAGE_PLACEHOLDER_ARGB: Int = 0xFFE9E6E1.toInt()
    /** 一覧のサムネイルの下地。 */
    const val THUMBNAIL_BACKGROUND_ARGB: Int = 0xFFF7F6F4.toInt()
    /** 一覧のサムネイルの図形の輪郭。 */
    const val THUMBNAIL_SHAPE_OUTLINE_ARGB: Int = 0xFFBDB8B1.toInt()
    /** 一覧のサムネイルの見出しと矢印（墨の半透明）。 */
    const val THUMBNAIL_INK_SOFT_ARGB: Int = 0x8C23211E.toInt()
    /** 一覧のサムネイルの領域の塗り（墨の半透明）。 */
    const val THUMBNAIL_REGION_FILL_ARGB: Int = 0x0F23211E
    /** マーカーの線（朱の半透明）。 */
    const val MARKER_ARGB: Int = 0x76C54B32
    /** 選択中の手書きの面（朱の半透明）。 */
    const val INK_SELECTION_FILL_ARGB: Int = 0x19C54B32

    val Paper = Color(PAPER_ARGB)
    val Ink = Color(INK_ARGB)
    val Vermilion = Color(VERMILION_ARGB)
    val Muted = Color(MUTED_ARGB)
    val Hint = Color(HINT_ARGB)
    val Outline = Color(OUTLINE_ARGB)
    val Toolbar = Color(TOOLBAR_ARGB)
    val CardBorder = Color(CARD_BORDER_ARGB)
    val ImagePlaceholder = Color(IMAGE_PLACEHOLDER_ARGB)
    val ThumbnailBackground = Color(THUMBNAIL_BACKGROUND_ARGB)
    val InkSelectionFill = Color(INK_SELECTION_FILL_ARGB)
}
