# PR 前の検証

この手順は PR 作成前の検証を扱います。PR 後の CI とレビューの収束は別の手順です。

1. Issue、依頼内容、Constitution、変更対象の Living Spec と architecture を確認し、Task Contract の
   停止条件と変更範囲を確定します。受け入れ条件ごとに、実装と観測可能な検証結果を対応付けます。
2. リポジトリの root で、現行 Android CI に対応する基本検証を実行します。

   ```powershell
   .\gradlew.bat :app:lintDebug
   .\gradlew.bat :app:detektMain :app:detektTest
   .\gradlew.bat :app:testDebugUnitTest
   .\gradlew.bat :app:assembleDebug
   pwsh -File scripts/check-public-boundary.ps1
   git diff --check
   git diff --check origin/main...HEAD
   ```

   macOS / Linux では Gradle コマンドを `./gradlew` に置き換えます。Room schema を変更した
   場合は生成 schema と追跡済み schema の一致も確認します。保存、gesture、アクセシビリティ
   などの変更では、該当する instrumentation test と Android emulator の確認を追加します。
   実装の形だけをなぞるテストではなく、利用者に見える振る舞いを検証します。
3. 差分と変更ファイル一覧を読み、秘密情報、個人情報、ローカルパス、非公開サービス情報、
   会話ログ、PRD の本文、HTML モックの内容が公開されないことを確認します。script は典型的な
   パターンを補助的に検出するもので、目視確認を置き換えません。
4. PR の説明に Issue、関連 spec、変更内容、標準から外れた判断、検証結果、未確認事項を記載します。

JDK、SDK、network、権限などの環境要因で検証を完走できないときも、実行可能な項目はすべて
実行します。未実行項目、理由、代替確認を PR に記録し、degraded verification を全項目の
成功と同一視しません。再現するコードの不具合は修正し、解消できなければ `HOLD` にします。

## Android required GMD と temporary quarantine

実行authorityはAndroidJUnitRunnerのcompiled APK discoveryとannotation filterです。
期待identity集合はcurrent-sourceに対応した[静的suite manifest](../../scripts/android-test-suites.json)と
実行時receiptで確認し、fresh XMLのactual identity集合・counter・deviceと照合します。
runbookに変動する総数・lane別件数は固定しません。過去のcensusや実測値は該当Issue/PRの証拠を参照します。

| Lane | Execution | 起動境界 |
| --- | --- | --- |
| required non-quarantined | NOT FlakyTest、runner の numShards=3 / shardIndex=0〜2 で3 shard に分割 | pull_request / main push / main指定の手動起動、required process gate |
| quarantine | FlakyTest | default branch schedule/manual |
| unfiltered full | filterなし | android-full.ymlのmanualのみ |

完全修飾名は `androidx.test.filters.FlakyTest` です。required non-quarantined は PR と main で
同じ job 定義（`managed-device-shard` の3 shard と、集約の `managed-device`）を使います。
各 shard は静的 manifest から求めた shard 別の期待 identity 集合と fresh XML を exact に照合し、
集約 job が全 shard の和集合を non-quarantined の期待 identity 集合と exact に照合します。
shard 間の重複・欠落・余剰、実行0件の shard、artifact の欠落は infra-invalid とし、green にしません。
失敗ジョブのみの再実行では、現在の集約 job と SHA・run_id が同一で、正の run_attempt が
集約 job の run_attempt 以下の artifact を照合対象とします。shard と集約の artifact 名には
run_attempt を付けて一意にし、同名 artifact の ID 順には依存しません。各 shard は数値として最大の
attempt のディレクトリを選び、その名前と metadata の由来 attempt を照合します。最新の artifact が
不正・失敗の場合に過去の成功へフォールバックしません。shard の upload 欠落・集約の download
失敗も成功扱いしません。外部から成功済み artifact が削除された場合など、取得一覧に現れない最新 artifact の
由来はこの照合単独では判別できないため、artifact は run 完了まで削除しません。過去 attempt 由来の shard も同じ exact identity・counter・device の検査を
行い、成否を緩和しません。集約の JSON と Job Summary に各 shard の由来 run_attempt を残します。
required check は集約 job の `Android 17 non-quarantined GMD` です。`@PrSmoke` の分類は manifest に
残りますが、CI の required lane としては起動しません。
quarantineの裁定、strict failure、sample判定、見直し判断は
[IME quarantine手順](ime-quarantine.md)を参照します。targeted契約は変更しません。

| Event | Basic | Required non-quarantined（3 shard + 集約） | Quarantine | Unfiltered full |
| --- | --- | --- | --- | --- |
| PR | RUN | RUN | - | - |
| main push | RUN | RUN | - | - |
| android.yml manual（main） | RUN | RUN | - | - |
| android-full manual | - | - | - | RUN |
| quarantine schedule/manual | - | - | RUN | - |
| targeted manual | 既存契約 | 既存契約 | 既存契約 | 既存契約 |

各eventのRUN/SKIPPEDをjob単位で確認します。quarantineとunfiltered fullはmain pushでは起動しません。
required non-quarantinedまたはquarantineのgreenをunfiltered fullのgreenとは扱いません。
manual fullの起動は `gh workflow run android-full.yml --ref <ref>` を使い、availability証明だけの
追加canaryは実行しません。通常mainと同じ検証を手動起動する場合は
`gh workflow run android.yml --ref main` を使います（inputsなし）。手動起動でmain以外のbranch/tagを
選んだ場合は全jobをSKIPします。手動起動でも検証内容・filter・receipt/XMLの合格条件はmain pushと同じです。
workflow/process requiredとserver enforced requiredを区別し、rulesetは変更しません。

ローカルのreceipt検証:

```bash
python3 scripts/check-android-test-suites.py validate --suite smoke
python3 scripts/check-android-test-suites.py validate --suite non-quarantined
python3 scripts/check-android-test-suites.py validate --suite quarantine
python3 scripts/check-android-test-suites.py validate --suite full
python3 scripts/check-android-test-shards.py plan
python3 -m unittest discover -s scripts/tests
```

receiptとshard計画はrunner XMLのexact identity照合にだけ使います。shardの選択はrunnerのnumShards/shardIndexが行い、
独自classifier/parserやselector生成を追加しません。
test bodyやproductionの差分はTask Contract内に限定し、timeout延長・assertion緩和・blind retryでgreen化しません。
PrSmoke/FlakyTestは `@Test` の前に置き、targeted preflightのdirect declarationを保持します。
test failure / Gradle failure / XML不足をgreen化せず、各laneのartifactと現行headを照合します。
filter intersectionのactualがcurrent-sourceの期待identity集合に一致しなければSTOPし、独自filterへ逃げません。
