# テキスト編集sessionの所有者と寿命

操作の正本は[テキストの1タップ編集](../../specs/017-single-tap-text-editing/spec.md)と
[外側タップによる確定・終了](../../specs/006-text-editor-dismissal/spec.md)です。
Back・囲み名・IMEは[通常キャンバスへの復帰](../../specs/007-neutral-canvas-interaction/spec.md)の
別契約を参照します。ここでは既存テキスト編集の状態所有者を整理し、入力仕様を変更しません。

## 所有者

[BoardSessionViewModel](../../app/src/main/java/com/thinkcanvas/BoardSessionViewModel.kt) はboardIdごとの
SessionにBoardState、saveState、TextEditorSession、ViewportHistoryを持ちます。
`textEditorFor`は既存sessionのeditorを返します。同じprocess内のActivity再生成を越えて保持しますが、
未確定draftをRoomへ永続化しません。OSによるprocess終了の場合に限り、下記のtask-bound退避から明示復元します。
`discard(boardId)`はそのsessionを除きます。

[TextEditorSession](../../app/src/main/java/com/thinkcanvas/canvas/TextEditorSession.kt) はテキスト、
囲み名、画像説明の状態を保持します。以下はテキスト部分のみです。画像説明や囲み名の状態遷移を
テキストと同一とみなして統合しません。

## テキストの状態

`TextEditorSession` はボードごとの process 内 state。Room schema と BoardSnapshot には含めない。

- `Draft`: `id: String?`（null は新規）、`x/y: Float`（world 座標）、`text: String`、`kind: TextKind`、`color: TextColor`、`sessionId: String`（生成時のみ新規 UUID、copy では維持）。
- `pendingDraftAcknowledgement: BoardSaveAcknowledgement?`: 明示 Done または外側確定の共通 commit path で返された同じ request の通知。
- `pendingNewElementId: String?`: 新規確定済み要素の ack 待ち中の二重表示を防ぐ。

遷移: Idle→Editing→cancel なら Idle（snapshot/history 不変）。Editing→Done または外側確定なら既存 validation/create/edit→Saving→対象 ack 成功で Idle。外側で最新 text が exact empty の新規 draft だけは無保存破棄→Idle。validation が変更を拒否した場合は既存 Done と同じ無変更終了。Saving→Failed→Retry→対象 ack 成功で Idle。Running/Failed/pending ack は外側 finalization と cancel を拒否し、既存 retry だけを利用する。同じ process の Activity recreation では3つとも維持する。ボード session の discard で破棄する。

## process 終了時の書きかけ

[DraftRecoveryViewModel](../../app/src/main/java/com/thinkcanvas/DraftRecoveryViewModel.kt) は、
既存の BoardSession の未確定テキストだけを観測し、変更から400ms後に task ごとの非公開ファイルを
Android AtomicFile で置き換えます。background 移行時は debounce を省略します。saved-instance state
は task token・ボードID・sessionId の参照だけを保存し、本文を Binder の Bundle に載せません。
同一 process の再生成では既存の editor が authority であり、二重に復元しません。
OS 復元の参照と退避本体の一致を検査し、同一ボードかつ未変更の元要素（新規の場合は対象なし）の
確認でのみ復元候補を出します。明示復元で書きかけが画面外の場合は表示領域だけを移動し、視点履歴を追加しません。
編集再開によって BoardSnapshot・Room・Undo/Redo を変更しません。
確定要求済みの draft は復元候補に含めず、既存の pending acknowledgement と retry の責務は変更しません。
明示終了時は退避を破棄し、新規 task では以前の task の退避を再利用しません。
保存処理の途中で OS が process を終了した場合やクラッシュ・force-stop は復元の保証対象外です。

## primary actionと選択

- 選択集合: 既存`Set<String>`。0/1件は通常primary action、2件以上は追加/解除。
- TextPrimaryAction: EDIT / ADD_TO_SELECTION / REMOVE_FROM_SELECTION。判定は入力集合を変更しない。
- EDITは既存Draft/sessionを1回開始する。明示menu編集の既存契約は維持する。
- ADD/REMOVEは選択集合と必要な選択表示だけを変え、Draft・board・保存・Undoを変えない。
- Draft/save/acknowledgement・active gesture ownerによるguardが先行する。保存schema変更なし。

## 確定と保存成功の境界

[CanvasScreen](../../app/src/main/java/com/thinkcanvas/canvas/CanvasScreen.kt) の `commitDraft` は
通常の完了と外側確定の共通入口です。変更があれば `onRequestSave` のacknowledgementを保持し、
同じackの完了を待ってdraftを閉じます。変更がなければ新しい保存をせずに閉じます。
`finalizeDraft` は保存guardとpending ackを先に確認し、外側操作から自動retryしません。
明示的な完了によるretryは既存の要求を再試行します。

`Draft.sessionId`は内容のcopyで変えず、新しい編集開始時に生成します。外側gestureの開始後に
内容が更新されても、同一sessionの最新値を扱います。古いsessionへの操作や保存成功が
別のeditorを閉じないことが境界です。Roomとqueueの契約は
[ボードの保存とデータ寿命](board-persistence.md)を参照します。

## 囲み名editorと破棄確認

- `RegionNameDraft`: `id` / `name` / `originalName` / `sessionId`。変更判定は `name != originalName`。`sessionId` は copy で保持し、再 entry で新規発行する。テキスト部分と同じく `TextEditorSession` に置き、同 process の再生成を越えて保持するが、Room へは永続化しない。
- 破棄確認 target: family と sessionId を組み合わせた文字列で識別し、同じ editor だけが破棄できる。dismiss は target だけを解除する。
- 遷移: Editing → Back → 変更なしなら Closed、変更ありなら Confirming。Confirming → Continue / dismiss → Editing、Discard → Closed。save guard 中は遷移しない。
- schema・履歴・保存 ownership は変更しない。新しい囲みの名前の破棄は名前 session だけを閉じ、作成・保存済みの囲みは削除しない。

## 他featureの一時状態と保存境界

- 007 の tools: `SpatialTool` / `InkKind` / `toolsExpanded` は saved-instance state へ保持する。preview と pointer 列は再生成で取り消す。
- 016 の pickupHint: nullable な案内文字列で、永続化しない。null は準備案内なし。通常 guidance と独立し、UI では pickup を優先する。成立 → held は保持し、slop 超過 / UP / cancel / Back / guard 失効 / pinch / stylus 切替で null に戻す。pointerInput の key には入れない。moving IDs は表示だけを導き、selection と Room は変更しない。Back は失効前の pickup 有無を捕捉して cue を消す。preview は priority 判定まで保持し、preview を持たない blank も取消 stage で消費する。
- 014 の feedback: 新規データモデルなし。feedback は既存 gesture 成立または作成・変更確定の副作用に限る。BoardSnapshot、Room schema、save acknowledgement、Undo/Redo、viewport history へ格納しない。テスト recorder は CompositionLocal に限り、本番 public API に注入点を足さない。
- 008 の move session: UI-local な一時状態で、gesture の identity と generation、開始時の対象 ID、DOWN の world anchor、最新の画面 pointer、active / cancelled を持ち、saved instance や Room へは保存しない。終了時は同期に owner を失効させ、frame と古い UP を拒否する。取消後に同じ owner を復元しない。frame の変更は viewport と preview だけに限り、world delta は camera 分を別に加算しない。保存と履歴は release で1回の move commit / Undo / save、cancel では0回とし、viewport の移動は内容の Undo としない。pointer と frame は UI thread で更新し、`dt` の大きな飛びは clamp する。world delta は `screenToWorld(latestPointer) − downWorldAnchor` とし、pointer・frame・release で同じ式を使う。UP は owner が有効で、generation が一致し、save guard が許可する場合に、最後の pointer を反映して確定する。

## 検証の入口と未確認の扱い

- [TextPrimaryAction](../../app/src/main/java/com/thinkcanvas/canvas/TextPrimaryAction.kt) と
  [単体テスト](../../app/src/test/java/com/thinkcanvas/canvas/TextPrimaryActionTest.kt):
  0/1件選択で編集、2件以上で追加/解除。入力集合を変更しない純粋な分岐です。
- [TextEditorDismissalTest](../../app/src/androidTest/java/com/thinkcanvas/canvas/TextEditorDismissalTest.kt):
  外側操作、更新後の内容、保存guard等の操作契約。
- native IMEの問題と隔離は[専用runbook](../runbooks/ime-quarantine.md)とIssue #106で扱います。
  文書の整理や一部suiteの成功を、未解明問題の解決や実機での再検証とみなしません。

詳細なpointer arbitration、画像説明の取消、IME/window focus制御はこの抽出の対象外です。囲み名の状態所有権は、上記「囲み名editorと破棄確認」の範囲で本書へ移しました。
元の007/012/013の契約と実装を参照し、未照合の部分を一般化しません。
