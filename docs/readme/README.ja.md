# 我在 · NearbyIM

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md)

我在（NearbyIM）は、LAN や対応する Bluetooth 接続でメッセージ、写真、ファイルを直接やり取りするオープンソースのアプリです。アカウントやクラウド上のチャットサーバーは不要です。

## ダウンロード

- [正式版 0.3.3](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3)
- [Android Next・iPhone・iPad・Mac 向け 0.4.0-preview.22](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22)
- [Windows UI 試験版](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22.windows-ui-lab.1)

公開プレビューと main の最新ソースでは内容が異なります。Android Next は従来版と別にインストールでき、データも別々に保存されます。iPhone/iPad 向け IPA はインストール前に署名が必要です。[インストールガイド](../releases/native-preview-install.md)

## 開発中の機能

Android Next と SwiftUI 版 iPhone/iPad は、引用返信、絵文字での返信、下書きへの転送、画像プレビュー、添付ファイルの送信前確認に対応しています。iPhone では会話から戻るとタブバーが再表示され、iPad の広いウインドウでは会話一覧とチャットが横に並びます。Windows・Linux 向けデスクトップ版と Rust 製 CLI/TUI もあります。

個別チャットは NIM4 でエンドツーエンド暗号化されます。「附近」は参加者や中継端末が読める公開チャットです。[無線接続の検証 #91](https://github.com/GHOST-AKU/wozai/issues/91)

## ビルドと資料

[ソースと各プラットフォームの案内](../../README.md) · [開発環境](../development.md) · [Terminal の使い方](../../terminal/README.md)

## ライセンス

[AGPL-3.0-or-later](../../LICENSE) · [Third-party notices](../../THIRD_PARTY_NOTICES.md)
