# Samsung Notes 4.4.46.23 — S Pen 統合の構造解析

対象: `Samsung Notes 4.4.46.23.apk`（`com.samsung.android.app.notes`, minSdk 29 / targetSdk 37）
手法: APK 展開 → AndroidManifest デコード → 11 個の DEX からクラス/メソッド参照/文字列を抽出（androguard）→
描画・入力関連クラスのバイトコードを逆アセンブルして処理の流れを確認。ネイティブライブラリは名前・構成のみ確認。

> このドキュメントは「どういう仕組みで書き味を出しているか」というアーキテクチャ上の知見だけをまとめたものです。
> Samsung のコード・ネイティブライブラリ・デバイス表などは一切本リポジトリに取り込んでいません。
> SuperGalaxyNotes の実装は、Android の公開 API（AndroidX 含む）だけで同じ「考え方」を独自に実装しています。

## 1. 全体構成

| レイヤ | 中身 |
| --- | --- |
| Java/Kotlin (`com.samsung.android.sdk.pen.*`) | 約 2,400 クラス。`engine` / `document` / `view` / `setting` / `recogengine` など。ほぼ全てが `Native_*` を呼ぶ薄いラッパー |
| ネイティブ (`lib/arm64-v8a/libSPen*.so`) | 約 110 本。**ペン種ごとに独立した .so**（`libSPenFountainPen`, `libSPenPencil3`, `libSPenMarker4`, `libSPenInkPen2`, `libSPenMontblanc*` …）、`libSPenSkia`（独自ビルドの Skia）、`libSPenEngine`, `libSPenPredictor`, `libSPenHwuiCompat`, `libSPenPdfiumB`（PDF） |
| フレームワーク連携 | `uses-library com.samsung.device`、`SEC_FLOATING_FEATURE_*`、`sem*` 隠し API（`View.semSetHoverPopupType` など） |

書き味の大部分はネイティブ側のブラシエンジンにありますが、**遅延を下げる仕組み自体は Android の公開 API の上に組まれている**のが重要な発見です。

## 2. 低遅延描画（最重要）

### 2.1 Front Buffer Rendering（FBR）
- `engine/androidgraphicslowlatency/SPenRendererAdapterAGLL` は **`androidx.graphics.lowlatency.GLFrontBufferedRenderer`** を直接使用。
  - `onDrawFrontBufferedLayer` → 書いている最中の線（wet ink）をフロントバッファへ直接描画（vsync を待たない）
  - `onDrawMultiBufferedLayer` → 確定済みの線を通常のダブル/トリプルバッファへ描画
  - 描画対象は `SurfaceView`。実描画はネイティブ（独自 Skia/GL）へ `SpenAGLLDrawInfo`（クリップ矩形・変換行列）を渡して行う。
- 描画ループは複数バックエンドを持ち、端末により切替: `SpenDrawLoopAGLL`（上記）、`SpenDrawLoopHWUI`、`SpenDrawLoopHwBuffer`、`SpenDrawLoopSurface`、`SpenDrawLoopTexture`。
- フレームワーク側の Samsung 独自アダプタ（`hwuicompat/SPenRendererAdapter`）が使えない場合のログ:
  `"Framework SPenRendererAdapter.isSupported(): false, using HwuiCompat"` → HWUI の GL functor（`RecordingCanvas::callDrawGLFunction2`）にフックするフォールバック。

### 2.2 端末ごとのレイテンシ設定 `SpenLatencyConfiguration`
- FBR 対応判定: Samsung 端末か / S Pen 搭載か（`SEC_FLOATING_FEATURE_FRAMEWORK_CONFIG_SPEN_VERSION` > 0 または `com.sec.feature.spen_usp`）/ 非対応機種リストに無いか。
- **Unbuffered dispatch**: `View.requestUnbufferedDispatch()` を使用（`Native_setUnbufferedDispatch`）。入力を vsync 単位にまとめず、S Pen のサンプリングレート（240Hz 等）のまま受け取る。
- **リフレッシュレート最大化**: `Display.getSupportedModes()` から同解像度で最も高いリフレッシュレートのモードを選び、ウィンドウに要求。`DisplayListener` で変化を監視。dVRR 端末は 120Hz 固定扱い。
- **予測（Prediction）**: 機種コード（モデル名の一部）→ 予測アルゴリズム ID のテーブルを持ち、ネイティブ `libSPenPredictor` に渡す。Chromebook 向けの別テーブルもあり。
- **パネルの物理回転**: タブレットはパネルのネイティブ向きが横の機種があり、FBR（画面回転と無関係に直接スキャンアウトされる）用に機種別の回転補正テーブルを持つ。

### 2.3 入力
- `MotionEvent` の **履歴点（`getHistorical*`）をすべて使用**、`getEventTimeNanos` / `getHistoricalEventTimeNanos` でナノ秒精度の時刻、`AXIS_TILT` / `getOrientation` / `getPressure` を取得。
- `SpenPalmDetector`（ネイティブ、しきい値付き）でパーム検出 → `onPalmTouchBegin/End`。
- ホバー: `ACTION_HOVER_*`、`SpenHoverPointerIcon`、ホバースクロール（`HOVERSCROLL_*`）。
- ペン着脱: `com.samsung.pen.INSERT` ブロードキャスト、`/sys/class/sec/sec_epen/epen_insert`。
- 書き心地の演出: `SpenPenSound`（ペン種ごとの効果音）。

## 3. データモデル — 「なぜ拡大すると荒れるのか」

- 内部モデルは**ベクター**: `SpenObjectStroke` は `getPoints / getPressures / getTilts / getOrientations / getTimeStamps` を保持。
- しかし描画は**ペン種ごとのネイティブ・ラスターブラシ**（テクスチャ・粒子・にじみ等）。これは PDF のベクター命令では表現できない。
- PDF 書き出し `SpenNotePdfExport` には `PDF_EXPORT_TYPE_IMAGE(0) / PDF(1) / RASTER(2) / VECTOR(3)` があり、
  引数なしコンストラクタの既定は **0 (IMAGE)**。PDF 注釈の保存（`PwTaskSaveBackup`）もこの既定コンストラクタを使用。
  → 手書きがページごとに画像化されるため、拡大でジャギーが出る（ユーザー観察と一致）。

## 4. SuperGalaxyNotes への反映

| Samsung Notes の手法 | SuperGalaxyNotes での実装（公開 API のみ） |
| --- | --- |
| GLFrontBufferedRenderer + SurfaceView | `androidx.graphics.lowlatency.CanvasFrontBufferedRenderer` による wet-ink レイヤ（`ink-android/WetInkLayer`）。非対応時は HWUI 描画へフォールバック |
| requestUnbufferedDispatch | ペン DOWN 時に `requestUnbufferedDispatch` |
| リフレッシュレート最大化 | 編集画面で同解像度・最大 Hz の `preferredDisplayModeId` を要求 |
| ネイティブ予測 | `androidx.input.motionprediction.MotionEventPredictor`（フォールバック描画時） |
| 履歴点・ナノ秒時刻・筆圧・傾き | すべて `InkPoint` に保存 |
| パーム検出 | ペン近接（ホバー）中/直後の指入力無視 + 接触面積しきい値 + `FLAG_CANCELED` 処理 |
| ラスターブラシ | **全ペンをベクター輪郭（塗りポリゴン）として生成**。画面表示も PDF 書き出しも同じ輪郭を使うので、どれだけ拡大しても劣化しない |
| PDF 書き出し（画像） | PDFBox で元 PDF ページを保持したまま、手書きをベクターパスとして追記 |

さらに Samsung Notes に無い **ブラウザ型タブ**（複数ノートを同時に開いて切替）を実装しています。
