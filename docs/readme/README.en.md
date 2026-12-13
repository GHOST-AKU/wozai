# 我在 · NearbyIM

[简体中文](../../README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md)

NearbyIM is an open-source local messenger for direct text, photo, and file transfers over a LAN or supported Bluetooth connection. It works without an account or a cloud chat server.

## Downloads

- [Stable 0.3.3](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3)
- [0.4.0-preview.22 for Android Next, iPhone, iPad, and Mac](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22)
- [Windows UI experiments](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22.windows-ui-lab.1)

The public preview packages predate the latest source on main. Android Next installs alongside the original Android app with separate data. The iPhone/iPad IPA requires signing before sideloading. See the [installation guide](../releases/native-preview-install.md).

## Current development

Android Next and the SwiftUI iPhone/iPad app support quoted replies, emoji replies, forwarding into a draft, photo previews, and attachment review. The iPhone chat list restores its tab bar after returning from a conversation. Wide iPad windows show the conversation list and chat side by side. Windows and Linux offer desktop clients, and Terminal provides a Rust CLI/TUI.

Private chat uses NIM4 end-to-end encryption. Nearby is a public lobby whose messages can be read by participants and relays. See [wireless validation #91](https://github.com/GHOST-AKU/wozai/issues/91).

## Build and documentation

[Source and platform guides](../../README.md) · [Development setup](../development.md) · [Terminal manual](../../terminal/README.md)

## License

[AGPL-3.0-or-later](../../LICENSE) · [Third-party notices](../../THIRD_PARTY_NOTICES.md)
