# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

日本語 · [English](README.en.md) · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

GalaxyのSystemUI、One UIホーム、Samsung Capture、画面を持つシステムアプリにガラス効果を適用するVector／libxposed対応モジュールです。クイックパネル、通知とロック画面、音量パネル、ホームのフォルダやドック、撮影の操作画面を個別に切り替えられます。

## 対応環境

Android 15（API 35）以降の `arm64-v8a` 対応Galaxyにインストールできます（`targetSdk 37`）。対象アプリのクラス・メソッド・フィールドを動的に照合し、条件を満たしたガラス効果を個別に適用します。

**Android 15（One UI 7・Beta）以降**では、One UIホームのドックやフォルダ、長押しメニューなどの各種メニューにガラス効果を適用できます。Edgeパネルの設定画面、SystemUI、Samsung Captureにも対応し、ほかのシステムアプリも適用範囲に一括追加できます（One UI 7はベータ対応）。

ドックは必要なメソッドを個別に照合するため、ホームのほかの効果が使えない場合でも動作することがあります。アプリの開閉や切り替えのアニメーション中も、ドックのガラス背景が壁紙の拡大・縮小や位置の変化に滑らかに追従します。

## 対応言語

アプリUIは以下の **10言語** に対応しています。

- English (`en`) / 日本語 (`ja`) / 한국어 (`ko`) / 简体中文 (`zh-CN`) / 繁體中文 (`zh-TW`) / Русский (`ru`) / Português (Brasil) (`pt-BR`) / Bahasa Indonesia (`id`) / Türkçe (`tr`) / Español (`es`)

初期設定では端末の言語に従います。Android 13 以降の **システム設定 → アプリ → Galaxy Glass Tools → 言語** から、アプリ単位で表示言語を変更できます。

## インストールと設定

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) または [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest) から署名済みリリースAPKをインストールします。モジュールを有効にする前でも、アプリ内でガラス効果をプレビューできます。
2. 旧アプリから移行する場合は、One UI Home Tweaksを0.21.52、Galaxy Capture Toolsを0.4.15以降に更新します。ガラスの設定は一度だけ引き継がれます。
3. Vectorなどのlibxposed API 102対応マネージャーでGalaxy Glass Toolsを有効にし、SystemUI、One UIホーム、Samsung Captureから使う対象を選びます。
4. 「適用先」タブで使う機能を選びます。ほかのシステムアプリにも適用する場合は「システムアプリを一括で適用範囲に追加」を押し、マネージャーで許可します。
5. 対象アプリを開き直します。SystemUIやOne UIホームは、対象プロセスを再読み込みして反映できます。

## システムアプリの適用範囲

標準のツールバー、タブ、検索バー、ナビゲーション、カード、ダイアログ、ポップアップ、下から開くシートに適用します。共有シート、Samsungキーボードの背景や候補欄、プリインストール版Chromeのツールバーには専用の描画処理があります。DeXのタイトルバーはSystemUIの適用範囲に含まれます。

画面を持たないシステムデーモンや、Google Play ストア、Google Play 開発者サービスなどは一括追加の対象外です。これらのGoogleアプリをVectorで手動追加すると、Galaxy Glass Toolsを開いたときにPlay Integrityの判定やroot・Zygiskの検知に影響する可能性をお知らせします。

「このまま使う」を選ぶと、対象アプリの画面にガラス効果を引き続き適用します。警告ダイアログと「適用先」タブの警告カードからは、「スコープから除外する」をタップして一覧のアプリをまとめて外せます。

Chromeのレンダラーなどの孤立プロセスと、Google Play 開発者サービスの画面を持たない一部のサブプロセス（`:unstable` など）からは、モジュールが自動でデタッチします。

仕事用プロファイルで使う場合は、そのプロファイルのシステムアプリをVectorの適用範囲に追加します。

認証画面や保護されたウィンドウ、パスワード入力時のキーボードは純正表示を使います。

## 「管理」タブ

- **対象を再読み込み** — Root権限を許可すると、One UIホームとSamsung Captureを個別に再読み込みできます。ホームはすぐに再起動し、Samsung Captureは次にスクリーンショットを撮るか画面録画を始めるときに起動します。録画や画面共有の実行中はSamsung Captureを再読み込みできません。
- **Material You** — オンにすると、Material 3のDynamic ColorでGalaxy Glass Toolsの配色が壁紙に合わせて変わります。オフの場合や非対応の端末では標準のブルーテーマを使います。
- **オープンソースライセンス** — [アプリ本体のライセンス](LICENSE)と[オープンソースライブラリのライセンス](THIRD_PARTY_NOTICES.md)を同じ画面で検索し、各ライセンスの全文を閲覧・コピーできます。同じ Apache License 2.0 の本文は複数のライブラリで共有しています。
- **クラッシュ保護を解除** — すべての対象アプリのブロックを手動で解除します。解除後は対象アプリを開き直すか、プロセスを再読み込みしてください。

## クラッシュ保護・省電力・軽量化

クラッシュ保護（CrashGuard）は、起動直後のクラッシュが続くと該当プロセスのフックを自動停止します。バックグラウンドでの応答停止（ANR）はカウントしません。モジュールまたは対象アプリのバージョンが変わると、そのプロセスの保護状態を自動でリセットします。

画面が静止している間は、ライブ背景キャプチャの更新間隔を段階的に最大1秒まで延ばして省電力化しています。

クイックパネルのタイル（QuickTiles）などは、DexKitでフック対象を動的に照合します。結果を機能ごとにメモリとストレージにキャッシュし、同じ解析の繰り返しを抑えます。

リリース版では、R8でDEXを縮小し、Vectorの適用対象となるプロセスごとのDEXメモリ使用量を削減しています。未使用リソースと不要なメタデータを削除し、`localeFilters` で対応10ロケールのみを収録、ネイティブライブラリを `arm64-v8a` に限定することでAPKサイズも抑えています。

## 開発・ライセンス

設計やビルド手順の詳細は[開発者向けドキュメント](docs/development.md)を参照してください。

本アプリは[MIT License](LICENSE)で公開しています。依存ライブラリのライセンスは[第三者ライセンス](THIRD_PARTY_NOTICES.md)で確認できます。

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
