# 我在 · NearbyIM

**简体中文** · [English](docs/readme/README.en.md) · [日本語](docs/readme/README.ja.md) · [한국어](docs/readme/README.ko.md)

我在是一款开源的近距离聊天应用。设备可以通过局域网或受支持的蓝牙路径直接收发消息和文件，无需账号或云端聊天服务器。同一局域网可以没有互联网。

## 下载

| 版本 | 适用场景 | 下载 |
| --- | --- | --- |
| **0.3.3 正式版** | Android 原版、Windows 和 Linux GUI 的日常使用。发行页也提供 Apple 与 Windows/Linux Terminal 的预览附件。 | [0.3.3](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3) |
| **0.4.0-preview.22** | 体验 Android Next、iPhone、iPad 和 macOS 新版。Android Next 安装包为 ARM64。 | [移动端与 Mac 预览](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22) |
| **Windows UI 特别预览** | 比较 Windows 前端方案。 | [Windows UI 特别预览](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22.windows-ui-lab.1) |

公开的 preview.22 安装包早于目前的 `main`。相同版本名下可通过发行页的源码提交和校验值辨别构建。0.3.3 正式版复用原 preview.4 / build 15 安装包。 [0.3.3 发行说明](docs/releases/0.3.3.md)

Android Next 与 Android 原版可以同时安装，各自保存设备身份、信任记录和聊天历史。iPhone 和 iPad 共用未签名 IPA，须签名后侧载。macOS 预览包含 Intel 和 Apple Silicon，采用临时签名。 [Apple 安装说明](docs/releases/native-preview-install.md)

## 开始聊天

1. 让两台设备连接同一局域网或热点。
2. 在 Android Next 或 iPhone / iPad 上，从「聊天」的连接图标进入设备发现。旧版桌面或 Android 可在「附近」选局域网并开启接收。
3. 选择对方设备并发起私聊，首次连接由接收方确认。需要验证身份时，在两台设备上核对安全码或二维码。
4. 发送文字、图片或文件。如果自动发现失败，可尝试用对方的 IP 和端口直连。访客网络、客户端隔离和 VPN 可能影响设备互访。

## 当前主线

| 客户端 | 已有能力 |
| --- | --- |
| **Android Next** | Compose 聊天界面、按日期分组的会话列表、引用和表情回复、转发到草稿、本机删除、图片预览与已读、附件确认清单、安全码扫描和系统会话通知。 |
| **iPhone / iPad** | SwiftUI 原生界面、照片和文件选择、发送前确认、照片预览和已读、引用和表情回复、本地通知。iPhone 返回列表时恢复 Tab 栏，宽屏 iPad 使用可调宽度的会话分栏。 |
| **macOS** | SwiftUI 原生分栏、局域网私聊、文件与图片预览、身份核验和实验性公共 BLE Mesh。 |
| **Windows / Linux GUI** | 局域网和经典蓝牙私聊、消息历史、照片和文件收发。Windows 另有 WinUI 3 Next 实验客户端。 |
| **Terminal CLI/TUI** | 独立 Rust 客户端，提供局域网发现、私聊、文件传输、交互式 TUI 和 JSON 命令。Windows/Linux 的公开附件见正式版发行页。 |

### 私聊与「附近」

- **私聊**使用 NIM4 / Noise 端到端加密。设备认可以及人工核验安全码是独立步骤。聊天记录和文件保存在本机，设备上的存储保护取决于系统与客户端。
- **「附近」**是公共聊天大厅。受支持的预览客户端可以发现邻居，并通过 Mesh 转发短消息。参与者和中继设备可读取公共消息。邻居数量只代表本机的直接连接。
- **送达与已读**各有独立含义。送达表示对端确认保存，已读依赖双方支持与设置。无线 Mesh 的正式三机验收和平台限制仍在跟踪。 [回执说明](docs/read-receipts.md) · [Mesh 验收 #91](https://github.com/GHOST-AKU/wozai/issues/91)

蓝牙和文件择路能力因平台、系统和硬件而异。iPhone 和 iPad 的本地通知依赖应用收到消息，系统挂起应用后直连链路无法持续收信。 [Android Next](docs/android-next.md) · [Apple](docs/apple.md) · [Windows](docs/windows.md) · [Linux](docs/linux.md) · [Terminal](terminal/README.zh-CN.md)

## 从源码构建

Android 需要 JDK 17、Python 3、Android SDK Platform 36 和 Build Tools 35.0.0。打包含 Mesh Core 的 Next 安装包还需要按仓库工作流准备 Rust 和 Android NDK。

```sh
./gradlew :app:assembleDebug :app:lintDebug
./gradlew :app-next:testDebugUnitTest :app-next:assembleDebug :app-next:lintDebug
```

Apple、桌面及终端构建入口见 [开发环境](docs/development.md) 和 [源码结构](docs/repository-map.md)。 [开发进度](docs/status.md) · [文档导航](docs/README.md) · [反馈问题](https://github.com/GHOST-AKU/wozai/issues)

## 许可证

项目源码采用 **AGPL-3.0-or-later**，另有说明的组件遵循其各自许可证。 [LICENSE](LICENSE) · [第三方组件声明](THIRD_PARTY_NOTICES.md)
