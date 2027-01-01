package com.thinkcanvas.data

/**
 * 保存するボードの命名に使う既定文字列。
 *
 * 保存済みデータとの互換を保つため表示リソース（strings.xml）とは切り離し、
 * data 層での既定名と複製接尾辞の値はこの定義だけに置く。
 */
object BoardNames {
    /** 初期ボード・新規作成時の既定名、および複製元が空名のときの代替名。 */
    const val DEFAULT_NAME: String = "無題のボード"

    /** ボード複製時に元の名前の末尾へ連結する接尾辞（先頭の半角空白を含む）。 */
    const val DUPLICATE_SUFFIX: String = " のコピー"
}
