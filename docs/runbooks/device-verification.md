# Android 実機確認

Windows ローカルの Android 17 Gradle Managed Device test は
[Windows GMD 検証](windows-android-gmd.md) の共通 launcher を使います。

## 配布経路

| 目的 | 経路 | applicationId |
| --- | --- | --- |
| same-repository PR ごとの一時確認 | Android checks の `think-canvas-debug-apk` artifact（7 日保存、PR 専用固定署名） | `com.thinkcanvas.internal.debug` |
| fork PR の一時確認 | Android checks の `think-canvas-debug-apk-ephemeral` artifact（7 日保存、run 固有署名） | `com.thinkcanvas.internal.debug` |
| 継続利用・更新確認 | `main` から手動実行する Internal APK release の pre-release | `com.thinkcanvas.internal` |

same-repository PR の artifact は専用の固定鍵で署名し、workflow の `run_number` を
`versionCode` に使います。新しい PR/run の APK は、同じ debug app をアンインストールせず
上書き更新できます。失敗した run の再実行では同じ `versionCode` です。

fork PR には repository secrets が渡らないため、従来どおり run 固有の debug 署名を使います。
この artifact は固定署名 artifact と区別し、継続更新には使いません。

PR debug と internal release は applicationId と署名鍵が異なり、相互に上書き更新されません。
端末では併存できます。

## PR debug 固定署名鍵の初期設定

internal release の鍵は PR build に再利用しません。PR 実機確認専用の PKCS12 keystore を
1 つ作り、以後の same-repository PR で固定して使います。

Windows PowerShell では、たとえば次のように作成します。パスワードはプロンプトで入力し、
コマンドや履歴に直接書きません。

```powershell
keytool -genkeypair -v `
  -keystore .\think-canvas-pr-debug.p12 `
  -storetype PKCS12 `
  -alias think-canvas-pr-debug `
  -keyalg RSA `
  -keysize 3072 `
  -validity 10000 `
  -dname "CN=ThinkCanvas PR Debug,O=ThinkCanvas,C=JP"
```

証明書の SHA-256 fingerprint は次で確認し、`SHA256:` の値を控えます。

```powershell
keytool -list -v `
  -keystore .\think-canvas-pr-debug.p12 `
  -storetype PKCS12 `
  -alias think-canvas-pr-debug
```

Base64 は画面へ表示せずクリップボードへ送れます。

```powershell
$bytes = [IO.File]::ReadAllBytes((Resolve-Path .\think-canvas-pr-debug.p12))
[Convert]::ToBase64String($bytes) | Set-Clipboard
Remove-Variable bytes
```

GitHub repository の **Settings → Secrets and variables → Actions → Repository secrets** に
次を登録します。

| Secret | 内容 |
| --- | --- |
| `THINKCANVAS_PR_DEBUG_KEYSTORE_BASE64` | PR debug 用 PKCS12 keystore の Base64 |
| `THINKCANVAS_PR_DEBUG_STORE_PASSWORD` | keystore のパスワード |
| `THINKCANVAS_PR_DEBUG_KEY_ALIAS` | 署名鍵の alias（上の例では `think-canvas-pr-debug`） |
| `THINKCANVAS_PR_DEBUG_KEY_PASSWORD` | 署名鍵のパスワード。PKCS12 では通常 store password と同じ値 |
| `THINKCANVAS_PR_DEBUG_CERT_SHA256` | 証明書の SHA-256 fingerprint。コロン有無・大文字小文字はどちらでもよい |

keystore とパスワードはリポジトリ外の安全な場所に保管し、別媒体にもバックアップします。
この PR 用鍵を失うか変更すると、既存の `com.thinkcanvas.internal.debug` をそのまま更新できません。
秘密鍵、パスワード、Base64 文字列は PR、Issue、ログ、リポジトリに載せません。

### 既存の PR debug app から固定署名へ切り替える

固定署名導入前の `app-debug.apk` は run ごとの debug key で署名されているため、最初の 1 回だけ
既存 debug app の削除が必要です。過去の CI runner の秘密鍵は保持していないため、この切り替えは
上書き更新できません。

ADB を使う場合は次だけを削除します。

```powershell
adb uninstall com.thinkcanvas.internal.debug
```

`com.thinkcanvas.internal` は別アプリなので削除しません。固定署名版を一度インストールした後は、
以後の same-repository PR artifact をアンインストールせず更新できます。

## internal release 署名鍵の初期設定

`internal-release` 環境の GitHub Actions Secrets に以下を登録します。

| Secret | 内容 |
| --- | --- |
| `THINKCANVAS_INTERNAL_KEYSTORE_BASE64` | PKCS12 keystore の Base64 |
| `THINKCANVAS_INTERNAL_STORE_PASSWORD` | keystore のパスワード |
| `THINKCANVAS_INTERNAL_KEY_ALIAS` | 署名鍵の alias |
| `THINKCANVAS_INTERNAL_KEY_PASSWORD` | 署名鍵のパスワード |

keystore はリポジトリ外の安全な場所に保管し、別媒体にもバックアップします。鍵または
パスワードを失うと、同じ applicationId の既存インストールを更新できません。鍵、パスワード、
Base64 文字列は PR、Issue、ログ、リポジトリに載せません。

## pre-release を作る

1. 配布する main commit で、Android checks の基本ジョブ（`lint・test・build・公開境界`）と
   main regression（`Android 17 non-quarantined GMD`）がどちらも成功していることを確認します。
   これが配布の前提です。あわせて対象機能のレビューを確認します。
2. GitHub Actions の **Internal APK release** を `main` で手動実行し、未使用の
   `vX.Y.Z-alpha.N` または `vX.Y.Z-dev.N` と、配布する main commit の 40 桁 SHA を入力します。
   workflow はその commit が main の履歴に含まれることを確認し、続けてその commit の check-runs で
   上の 2 つのジョブが成功していることを確かめます。どちらかが失敗・実行中・未実行（check-run が
   ない）なら、理由を出力して署名・ビルドより前に配布を止めます。同じジョブを再実行した場合は
   最新の結果で判定します。止まった場合は CI を直すか、成功している別の commit を指定します。
3. workflow が lint・単体テストを通し、APK の署名、applicationId、versionCode を検証してから
   pre-release に `think-canvas.apk` を添付します。`versionCode` にはこの workflow の
   `run_number` を使うため、新規実行ごとに増えます。失敗した実行の再実行では同じ値です。
4. Release の説明と APK を確認します。直接リンクは
   `https://github.com/reitojike/think-canvas/releases/download/<tag>/think-canvas.apk`
   です。`releases/latest/download/...` は pre-release を指さないため使いません。

## 端末で確認する

1. 初回は Android の設定で、ダウンロードに使うアプリに「不明なアプリのインストール」を
   許可します。
2. PR の変更を確認する場合は same-repository PR の `think-canvas-debug-apk` を取得し、
   `app-debug.apk` をインストールします。2 つの異なる PR/run artifact で上書き更新が成功することを
   Issue #113 に記録します。
3. internal app は pre-release の `think-canvas.apk` を使います。Obtainium を使う場合は
   `https://github.com/reitojike/think-canvas` を登録し、pre-release を含める設定と APK asset
   `think-canvas.apk` を選びます。
4. 次の pre-release を公開したら、同じ internal app として更新できること、端末内のボードが残ることを
   確認します。更新に失敗した場合は applicationId、署名証明書、versionCode を調べます。
5. キャンバス操作の実機確認は Issue #3 に、端末機種・Android バージョン・確認した操作・結果を
   記録します。

PR debug 固定署名の初回インストールと 2 run 間の上書き更新を確認するまで Issue #113 は完了にしません。

## TalkBack で実機確認する（下書き）

> [!NOTE]
> この節は実機での TalkBack 一周確認を実施する前の**手順の下書き**です。実機で確認した手順ではないため、初回の実地確認を通じて表現・順序・前提を見直し確定します。

### 対象と確認表

- 個別の確認項目・出典・静的照合の結果は [TalkBack 確認表](talkback-checklist.md) を参照します（対象 Living Spec: `007` / `009` / `010` / `011`、管理 Issue: [#236](https://github.com/reitojike/think-canvas/issues/236)）。
- Switch Access や音声入力への全面的な対応は対象外です。
- 自由配置キャンバス上の読み上げ順序の規則など仕様の判断が要る論点は、確認の場で決めず、観察した事実と違和感をそのまま記録します。

### 事前準備と TalkBack の有効化

1. 上記「端末で確認する」の手順で、確認対象のビルド（PR debug APK または internal pre-release）を実機にインストールし、起動できる状態にします。
2. [TalkBack 確認表](talkback-checklist.md) の「実機確認の記録情報」に挙げた項目（実施日・端末機種・Android バージョン・TalkBack バージョン・対象ビルド（APK 種別 / commit）・実施者）を控え、下記「結果の記録先」の Issue / PR に記録します。確認表のファイルには書き込みません。
3. Android の設定から TalkBack を有効化します（例: **設定 → ユーザー補助 → TalkBack**）。確認中にオン／オフを切り替えやすいよう、音量キー同時押し等のショートカットを有効にしておくと便利です。
4. 確認に使う基本操作（左右スワイプでフォーカス移動、ダブルタップで選択項目を実行、2 本指操作でキャンバス移動／スクロール、システム戻る操作）が端末で動作することを確かめます。

### 一周フローの実施手順（骨子）

TalkBack を有効にした状態で、次の 6 段階を順に一周します。各段階の括弧内は対応する [TalkBack 確認表](talkback-checklist.md) の要件 ID です。

1. **作成**（`007-05`）
   - キャンバス右下のlauncherからツールパレットを開閉できること（閉じているときは「図形ツールを開く」、展開中は「図形ツールを閉じる」と読み上げ、閉じると元のラベルに戻る）、およびパレット内の各ツール（四角・丸・囲み・矢印・「まとめて選ぶ」のアクセシビリティ操作、ペン・マーカー等）へ到達・実行・終了できることを確認します。
2. **編集**（`007-01`〜`007-04`, `007-06`, `009-05`）
   - テキストの作成・編集と囲み名編集（「囲みの名前を編集」→「囲みの名前」→「完了」）を行い、「やめる」「完了」「閉じる」などの終了操作に到達できることを確認します。
   - 未確定の変更がある状態でシステム戻る操作を行い、破棄確認（「編集内容を破棄しますか？」→「編集を続ける」「破棄する」）が読み上げ・操作でき、確認継続で編集へ戻れること、および段階的な Back 優先順が崩れないことを確認します。
   - 端末の文字サイズ（フォントサイズ）を拡大した状態や画面幅が狭い状態でも、破棄確認と終了操作へ到達できることを確認します。
3. **移動**（`009-02`, `009-04`, `010-01`〜`010-04`）
   - 視点を移動した後に画面右下の「前の視点へ戻る」「次の視点へ進む」および「倍率を切り替える、…」を操作し、編集の「戻す」「進む」との区別・利用不能方向の無効読み上げ・システム戻る操作との分離・パレット展開中の操作可否・ボタン位置の安定性を確認します。
   - 単一または複数の要素を選択したまま画面外へ移動し、画面端の方向インジケーター（「選択対象、…へ移動」）の読み上げと移動操作で対象へ戻れること、他の操作領域と重ならないことを確認します。
4. **検索**（`009-01`, `009-03`）
   - 「ボード内を検索」→「ボード内を探す」で検索し、現在の検索結果が画面外にある状態にして方向インジケーター（「現在の検索結果、…へ移動」）の読み上げと移動操作を確認します。
   - 異なる検索結果と選択対象が同時に画面外にある状態（最大 2 個）を作り、左右スワイプで「検索 → 選択」の順で識別できることを確認します。
5. **共有**（`011-01`〜`011-04`）
   - ブラウザやメモアプリ等からテキストを ThinkCanvas へ共有し、preview ダイアログ（「共有テキスト」、共有本文、「取り込み先: …」、「取り込み先を変更」、「取り込む」、「キャンセル」）の読み上げと操作を確認します。
   - 「取り込み先を変更」または候補なし起動で picker ダイアログ（「取り込み先を選択」）を開き、各ボード名・選択状態（「選択中／未選択」やラジオボタン）・「新しいボード」・「キャンセル」の読み上げと操作を確認します。
   - テキスト編集中に共有を受けた際の保留通知と編集完了後の preview 表示、保存中／失敗・再試行時の表示（再現可能な範囲）、システム戻る操作での取消も確認します。
6. **ボード管理**（4 spec 外の横断確認）
   - 「ボード一覧を開く」または段階的なシステム戻る操作でボード一覧へ戻り、ボードカード（ボード名・最終編集日の読み上げ）、カードの長押し／アクセシビリティ操作（「…の操作」）からの名前変更・複製・画像で共有・削除（確認ダイアログおよび「元に戻す」Snackbar）、「すべてのボードを検索」、「新しいボード」作成を一通り確認します。

### 結果の記録先

- 検証の記録はリポジトリに残さず、[Issue #236](https://github.com/reitojike/think-canvas/issues/236) または該当する pull request に記録します。[TalkBack 確認表](talkback-checklist.md) は再利用する要件一覧と確認の観点として使い、「実機確認の結果」欄・「備考」欄・「静的照合の結果」欄へ結果を書き込みません。
- 各要件の合否と観察内容（読み上げ文言の違和感、フォーカス迷子、到達不可など）は、確認表の要件 ID を添えて Issue / PR に記録します。
- 一周確認の全体サマリ、確認環境、見つかった不足の一覧と機能ごとの Issue 分割も [Issue #236](https://github.com/reitojike/think-canvas/issues/236) に記録します。

## 書きかけの process 終了時復元（#294）

計装の DraftRecoveryActivityTest は、Activity 再生成前に ViewModelStore を空にして通常の
saved-instance-state 経路を使う決定的な代替確認であり、OS の process 終了そのものとは区別する。
以下は test 専用のエミュレータ上の debug アプリと合成ボードだけで実施する。利用者の端末・データを
消したり、force-stop や task swipe を OS による process 終了の代用にしたりしない。

1. ボードで既存または新規テキストを編集し、本文・位置・文字種・色を記録する。
   「完了」せずに Home へ戻る。退避は非同期なので少し待ち、バックグラウンド状態を確かめる。
2. test 専用デバイスの debug applicationId について adb -s <test-device> shell pidof <debug-package> を記録し、
   adb -s <test-device> shell am kill <debug-package> を実行する。pid が無いことを確かめ、
   履歴から同じ task を再開する。新しい pid と同じボードの復元確認を記録する。
3. 復元前は保存済み内容が変わっていないこと、復元を押した後に本文・種類・色・位置が戻り
   編集状態のままであることを確認する。その後「完了」し、再開して確定済み内容が1回だけ反映されることを確かめる。
4. 別の合成 draft で「破棄」を選び、保存済み内容の不変を確かめる。明示終了後の新しい task では復元を
   出さないこと、別のボードに誤復元しないことも確認する。

対象 APK の hash、実行前後の pid、各シナリオの成否を Issue/PR に記録する。
