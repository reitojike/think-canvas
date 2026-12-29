# Feature Specification: Android共有からテキスト・画像を取り込む

**状態**: 現行仕様（Living Spec）。検証結果・未確認事項は関連 Issue / PR を参照。
**Input**: [Issue79](https://github.com/reitojike/think-canvas/issues/79)のdestination/placement A/Aと明示task終了B。PR90/Issue77完了後のslice。

## Clarifications

### Session 2026-10-04

- 画像共有（[Issue #292](https://github.com/reitojike/think-canvas/issues/292)）: 静止画1枚を既存確認経路で取り込み、検証済み素材のサムネイルと取り込み先を表示する。位置・サイズは確定後の選択先の視点で決める。
- destination: warm/coldとも表示中board、なければ最後に開いた有効なboardを初期候補とする。内容とboard名のpreviewを必ず表示し、変更可能。有効候補なしはpicker。
- placement: preview確定後、取り込み先で表示する視点の中央付近へ一つのtextまたは画像を追加する。画像のサイズは013の初期配置規則を使う。自動整列/重なり回避は行わない。
- 明示task終了: 未保存の要求を次回起動へ持ち越さないB。保存済み内容をUI ackの有無で削除しない。OSによるprocess終了とtask restorationは取消と区別し、同じ受理済み要求を重複追加しない。

## User Scenarios & Testing

### User Story 1 - 共有内容と取り込み先を確認する (Priority: P1)

利用者は他アプリの共有メニューでThinkCanvasを選び、内容とboard名を確認して一つのテキストを追加する。

**Why this priority**: コピーして貼り付ける手間を減らし、取り込み先の誤りを防ぐ。
**Independent Test**: warm/coldの共有、候補なし、取り込み先変更、取消を実行し、内容・位置・保存回数を照合する。

**Acceptance Scenarios**:

1. **Given** 表示中board、**When** 文章を共有、**Then** 内容とそのboard名をpreviewし、確認前の内容変更は0件。
2. **Given** boardを表示していない、**When** 文章を共有、**Then** 最後に開いた有効boardを候補にし、なければpickerを表示する。
3. **Given** preview、**When** 別boardを選択して取り込む、**Then** 選んだboardだけに視点中央付近の一つのtextを追加する。
4. **Given** URLや改行を含む共有内容、**When** 取り込む、**Then** 通常のテキストとして内容を保持し、URLの情報を取得しない。
5. **Given** preview/picker、**When** 取消、**Then** 内容・配置・編集Undo/Redo・取り込みによる保存要求を変更しない。

### User Story 2 - 再生成や保存失敗で二重追加しない (Priority: P1)

利用者は回転、OSによるprocess終了、保存失敗を経ても、同じ取り込みが二重に追加されない。

**Why this priority**: 内容の重複と保存済み内容の取り消しを防ぐ。
**Independent Test**: 受理・内容追加・耐久保存・UI完了通知の各境界で新しいownerへ復元し、要求identityと保存内容を照合する。

**Acceptance Scenarios**:

1. **Given** 同じ共有要求、**When** Activity再生成、**Then** previewまたは保存状態を継続し、内容を追加し直さない。
2. **Given** 取り込み確定後で保存完了が不明、**When** OSのtask restoration、**Then** 実際の保存完了を確認し、完了済みは再追加しない。未完了は明示再試行を待つ。
3. **Given** 保存成功後でUI ack前、**When** 再生成またはtask終了、**Then** 保存済み内容を保持する。後からUndoで要素が消えていても同じ要求を再適用しない。
4. **Given** 保存失敗、**When** 再試行、**Then** 同じ要求・要素identity・確定内容と位置を使い、別の追加や別Undo単位を作らない。
5. **Given** 未保存の取り込み、**When** 利用者がtaskを明示的に閉じて新しく起動、**Then** 保留要求を持ち越さない。保存成功済み内容は保持する。
6. **Given** 同じ文章または画像を改めて別の共有操作で受信、**When** それぞれ確認、**Then** 別要求として一つずつ追加できる。

### User Story 3 - 既存編集と読み上げを守る (Priority: P2)

利用者は編集中に共有を受けても未確定編集を失わず、読み上げで取り込み先と確定/取消を識別できる。

**Why this priority**: 受信によって既存editor・保存・通常Backを壊さない。
**Independent Test**: editor/IME/tool/preview/modal/保存制限中の受信、制限終了後のpreview、stale確定、読み上げsemanticsを照合する。

**Acceptance Scenarios**:

1. **Given** 既存編集・操作または保存制限、**When** 共有受信、**Then** 元の操作を黙って終了せず、取り込みを保留して通知する。
2. **Given** 制限終了後のpreview、**When** 取り込み操作または古いaction、**Then** 最新状態で一回だけ受理し、利用不能時のactionを拒否する。
3. **Given** TalkBack利用、**When** previewとpickerを操作、**Then** 共有内容・board名・選択状態・確定/取消・失敗/再試行を識別できる。

### User Story 4 - 画像を共有から持ち込む (Priority: P1)

**Acceptance Scenarios**:

1. **Given** 他アプリが JPEG/PNG/WebP の静止画を1枚共有、**When** 取り込み画面を開く、**Then** 検証済み画像のサムネイルと候補ボードを確認し、変更・取消・確定できる。確定前に画像要素を追加しない。
2. **Given** 確認済みの画像と選択先、**When** 取り込む、**Then** 選択先の視点中央付近に縦横比を保った画像要素を1つ追加し、Undoと保存は各1回とする。元URIが失効しても保持する。
3. **Given** 未確定編集または保存Running/Failed、**When** 画像を受信、**Then** 既存操作に割り込まず、同じDeferredの条件で確認を保留する。
4. **Given** 確認前/確定後/保存完了付近のActivity・task復元、**When** 再開する、**Then** 同じ安定IDとreceiptで復元し、重複追加しない。明示取消・task終了では未参照の素材を解放する。
5. **Given** 非画像・破損・アニメーション・上限超過・複数共有・読取失敗、**When** 受信、**Then** 失敗または対象外を明示し、既存ボードを変更しない。

### Edge Cases

- 対象外の形式、空/不正な共有内容、読み込み失敗は追加しない。内容を黙って切り詰めない。
- 候補boardがなくなっていればpickerへ戻し、別boardへ黙って追加しない。確定後の保存先消失は失敗として扱う。
- 一件の取り込みが保留/処理中なら、別の新しい共有要求は利用者に再共有を案内する。既存要求を上書きしない。
- 保存完了は耐久保存の事実をauthorityとし、UI表示や現在の要素の有無だけでは判定しない。
- previewで取り込み先を選ぶだけではboardの内容を変更しない。空のpickerからのboard作成は既存の明示的な作成操作として扱う。
- URL、本文に含まれる機密情報、改行は通常textとして扱い、外部取得や送信を開始しない。

## Requirements

### Functional Requirements

- **FR-001**: Android共有メニューでplain text/URLまたはJPEG・PNG・WebPの静止画像の受け取り先として表示する。対象は単一のACTION_SEND共有とする。
- **FR-002**: warm/coldとも表示中board→最後に開いた有効board→pickerの順で初期候補を決める。
- **FR-003**: 内容とboard名のpreview確認を必須とし、取り込み先を変更可能にする。確認前に内容を追加しない。
- **FR-004**: 確認した内容を選択先の表示する視点中央付近へ一つの通常textまたは画像要素として追加し、既存creation/Undo/save authorityを使う。
- **FR-005**: 通常の成功時は一つの編集Undo単位と一つの保存要求で取り込む。配置の自動整列・重なり回避を行わない。
- **FR-006**: preview/pickerの取消では内容・配置・編集Undo/Redo・取り込みの保存要求を変更しない。
- **FR-007**: 既存editor/IME/tool/preview/modalや保存Running/Failed/pending ackを保護し、取り込みを保留する。確定は最新状態を再確認する。
- **FR-008**: 受理した一つの要求に安定した要求・要素identityを持たせ、Activity/process再生成や同じ要求の復元で二重追加しない。
- **FR-009**: 内容の耐久保存と同じ要求の完了を一つの保存境界にする。完了済み要求を要素の削除/UndoやUI ackの欠落によって再適用しない。
- **FR-010**: 保存失敗は同じ確定内容・位置・identityで明示再試行する。自動retryせず、未確定の保存結果を先に照合する。
- **FR-011**: OSのtask restorationは取消と区別する。明示task終了後の新規起動へ未保存要求を持ち越さず、保存成功済み内容を削除しない。
- **FR-012**: 内容一致だけで別の共有操作を重複扱いしない。別要求は別の確認と追加になる。
- **FR-013**: payload・素材URIをlog/外部serverへ出さず、URLの情報取得や自動network accessを行わない。保存は端末内に閉じる。
- **FR-014**: preview/pickerの内容、board名、選択、確定/取消、保存状態/再試行を読み上げ可能にし、通常のBackと既存編集終了契約を維持する。
- **FR-015**: 一件の保留要求を別要求で上書きしない。対象外/不正/空の受信は安全に拒否し、既存boardを変更しない。
- **FR-016**: 画像共有は一時URI権限で既存013のbounded copy・実ヘッダ検証・素材化を行う。MIME申告のみで受理せず、64 MiB/100 MP等の既存上限、静止画のみの制約を維持する。checkpointには検証済み素材参照と寸法・位置を記録し、元URI・ファイル名・Bitmapは保存しない。
- **FR-017**: 確認画面はサムネイルを表示し、読込不能時には失敗を表示して確定を拒否する。取消可能とし、OCR・トリミング・自動キャプション生成は行わない。

### Key Entities

- **共有要求**: 一つの受信、共有本文または検証済み画像素材参照、安定identity、候補/確定したboard、確定位置、preview/受理/保存/失敗/完了/取消状態。
- **取り込み完了記録**: 同じ要求の内容が耐久保存された事実。現在の要素やUI ackとは独立する。
- **取り込み先候補**: 表示中または最後に開いた有効board、または利用者がpickerで選んだboard。

## Success Criteria

### Measurable Outcomes

- **SC-001**: 有効候補のあるwarm/coldで必須previewから一回の確定で取り込め、候補なし/変更/取消も検証できる。
- **SC-002**: 通常の一要求につきtextまたは画像一つ・編集Undo単位一つ・保存要求一つ。取消による内容/保存変更は0件。
- **SC-003**: Activity/process復元、保存成功とUI ackの間、完了後Undoの各境界で、同じ要求の重複追加は0件。別共有した同一本文は二件として取り込める。
- **SC-004**: 失敗/再試行、OS復元と明示task終了、既存編集/保存制限、読み上げ操作、payload privacyの主要経路を検証できる。
- **SC-005**: 既存boardを失わず更新でき、受信/復元経路の回帰と現行headの必須検証・reviewを収束させる。

## Assumptions

- 外部contractはACTION_SEND + text/plain + EXTRA_TEXT、または image/jpeg・image/png・image/webp + EXTRA_STREAM の単一content URI。URLは普通のtextで、他のbinary/SEND_MULTIPLE/動画・アニメーション/metadata取得/cloud inbox/AI要約は対象外。
- A/AとBはIssue79本文のPO決定をauthorityとする。現行Spec005/006/007の既存保存/編集終了/Back、Spec010のboard別視点authorityを維持する。
- v1 previewは本文の確認と取り込み先変更を行い、本文の編集は取り込み後の既存text editorで行う。
- OSが同じtaskを復元する場合の状態と、明示task終了後の新規起動を分ける。一般の編集Undo stackをprocess再起動後に永続復元する要件は追加しない。
- 親#81の2026-10-13横断dogfooding受入報告では、複数機能の組み合わせ、小画面、大きい文字で問題なしと記録した。TalkBack個別操作は未確認のまま今回の#81完了対象外とし、本仕様の読み上げ要件と既存テストは維持する。
