# SuperGalaxyNotes

Galaxy（S Pen）のための、**ベクター手書きノートアプリ**（Android 10 以上）。

- GoodNotes のような使い勝手：ノートのライブラリ、PDF への書き込み、ペン／蛍光ペン／消しゴム／投げ縄、ページ追加、取り消し・やり直し
- **ブラウザのようなタブ**：複数のノートや PDF を同時に開いて、タブで切り替え（各タブのスクロール位置・ズームを保持）
- **すべての手書きがベクター**：画面表示も PDF 書き出しも同じ輪郭データ。どれだけ拡大しても荒れない
- **Samsung Notes と同じ低遅延の仕組み**（フロントバッファ描画など）を公開 API で実装 → Web アプリ型の Android 版 GoodNotes のようなラグがない

Samsung Notes の APK を解析した内容は [docs/SAMSUNG_NOTES_ANALYSIS.md](docs/SAMSUNG_NOTES_ANALYSIS.md) にまとめています。

## 機能

| 分類 | 内容 |
| --- | --- |
| ペン | 万年筆（筆圧＋速度で太さ変化）/ ボールペン / 鉛筆 / 蛍光ペン（下に描画・乗算で書き出し）。色・太さ |
| S Pen | ペンで書き・指でスクロール＆ピンチ（S Pen 検出で自動切替）、**サイドボタン押しながらで消しゴム**、ホバー時にペン先サイズのカーソル表示、旧 Samsung 独自のペンボタンイベント（action 211〜214）にも対応、パームリジェクション |
| 消しゴム | 部分消しゴム（ストロークをベクターのまま分割）/ ストローク消しゴム。1 ジェスチャ＝1 回の取り消し |
| 投げ縄 | 囲んで選択 → 移動・拡大縮小・色変更・複製・削除 |
| ページ | 無地 / 罫線 / 方眼 / ドット / コーネル、A4・A5・Letter・ワイド、ページ追加・削除 |
| PDF | 読み込み（「共有」「アプリで開く」からも可）、拡大時は表示範囲だけ高解像度で再レンダリング |
| 書き出し | **ベクター PDF**。読み込んだ PDF は元のページ（テキスト・図形）をそのまま残し、その上に手書きをパスとして追記 |
| 保存 | 自動保存（変更のあったページだけ書き込み）、取り消し 300 ステップ |
| Galaxy | 120Hz 等の最大リフレッシュレートを要求、DeX / マルチウィンドウ / Fold の画面サイズ変更に追従 |

## インストール

GitHub Actions の各実行（Actions タブ → **Android CI** → 最新の実行）の Artifacts にある
`SuperGalaxyNotes-apk` をダウンロードし、`app-release.apk`（または `app-debug.apk`）を端末にインストールしてください。
（現状 release も debug 鍵で署名しています。ストア配布時は独自の鍵に差し替えてください。）

## 構成

```
ink-core/      純 Kotlin（Android 非依存）。ストローク整形・ベクター輪郭生成・消しゴム・投げ縄・Undo・保存形式
ink-android/   Android 描画/入力層。InkCanvasView（ページ・ズーム・入力）、WetInkLayer（フロントバッファ）、PdfPageSource
app/           Compose UI（タブ、ライブラリ、ツールバー）、PDF 読み込み・ベクター書き出し（PDFBox）
```

### 描画パイプライン

1. **入力**: `MotionEvent` の履歴点をすべて取り込み（筆圧・傾き・向き・ナノ秒時刻）。ペン DOWN で `requestUnbufferedDispatch`。
2. **整形**（`StrokeShaper`、因果的）: 手ぶれ補正・間引き・筆圧/速度 → 半径。因果的なので書いている最中と確定後で形が変わらない。
3. **ウェットインク**: 新しく増えた区間の輪郭だけを `CanvasFrontBufferedRenderer` でフロントバッファに直接描画（vsync 待ちなし）。
   半透明ペンやフロントバッファ非対応端末では HWUI 描画＋`MotionEventPredictor` による予測にフォールバック。
4. **確定**: ペンを離すとストロークを文書に追加し、ページごとの `RenderNode`（ベクター描画リスト）を再記録。次のフレームが画面に出たらウェット層を消去。
5. **輪郭**（`StrokeOutliner`）: 中心線を Catmull-Rom で細分化し、折り返しが起きる箇所で分割した「丸キャップ付きリボン」の集合として出力。
   全ポリゴンの向きが揃っているので non-zero 塗りで正しく合成され、画面（Skia）でも PDF（`f` 演算子）でも同じ形になる。

### 保存形式

`files/notebooks/<id>/notebook.sgn`（メタデータ）、`pages/<pageId>.ink`（ストローク、deflate 圧縮、生の点列＋筆圧・傾き・時刻を無劣化で保存）、
`source.pdf`（読み込んだ元 PDF、変更しない）。

## ブラウザ版（今後）への流用

別リポジトリで作る Chromium ベースの「ペンで書き込めるブラウザ」に向けて、次のように分けています。

- `ink-core` は Android/JVM 非依存の純 Kotlin。将来 Kotlin/Native や C++ 移植もしやすいよう、入出力は配列ベースの単純な形。
  ブラウザでは「Web ページ（URL＋スクロール位置）＝ 1 ページ」として `Notebook`/`Page` をそのまま使える想定。
- `ink-android` の `InkEditorView` は任意の View の上に重ねられる構成（`WetInkLayer` は透明 SurfaceView）。
  Chromium の `ContentView`/`WebView` の上に重ね、ページ座標とスクロール量を `InkCanvasView` のビューポートに同期させれば、
  同じ低遅延描画とベクター保存がそのまま使える。
- 書き出しは PDF のほか、輪郭ポリゴンをそのまま SVG パスに変換可能（テスト `SvgPreviewTest` 参照）なので、Web ページへの重ね描き表示にも使える。

## ビルド

```bash
./gradlew -p ink-core test      # エンジンの単体テスト（Android SDK 不要）
./gradlew assembleDebug         # APK
./gradlew connectedDebugAndroidTest   # 端末/エミュレータでのスモークテスト（スタイラス入力を注入）
```

CI（`.github/workflows/android.yml`）は push ごとに、単体テスト → APK ビルド → エミュレータでのスモークテスト
（S Pen 入力の注入、サイドボタン消しゴム、ズーム、PDF 読み込み→書き込み→ベクター書き出しの検証、スクリーンショット）を実行します。
