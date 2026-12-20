<p align="center">
  <a href="brand/nearbyim-connect.svg"><img src="docs/readme/nearbyim.svg" width="440" alt="我在 · NearbyIM"></a>
</p>

<h3 align="center">没有互联网，也能聊天、传文件。</h3>

<p align="center">
  <a href="https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3"><strong>下载 0.3.3</strong></a> &nbsp;·&nbsp;
  <a href="https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22">试用 0.4</a> &nbsp;·&nbsp;
  <a href="#-开始聊天">快速上手</a>
</p>

<p align="center">
  <a href="#界面与安装包"><img src="docs/readme/nearbyim-preview.png" width="100%" alt="左侧是 Windows Next 实验版的文件传输会话，右侧是 iPhone 预览版的聊天列表"></a>
  <br>
  <sub><a href="docs/screenshots/windows-next/README.md">Windows Next 实验版</a>　·　<a href="https://github.com/GHOST-AKU/wozai/releases/download/v0.4.0-preview.22/iphone-portrait.png">iPhone 预览版</a></sub>
</p>

<p align="center">
  <strong>我在</strong> 是一款开源的近距离聊天应用。连上同一个 Wi-Fi 或热点，就能直接收发消息和文件。<br>
  无需注册，私聊端到端加密，记录留在本机。
</p>

<p align="center">
  <a href="#-平台状态">平台支持</a> &nbsp;·&nbsp;
  <a href="#-安全与隐私">安全与隐私</a> &nbsp;·&nbsp;
  <a href="docs/README.md">开发文档</a> &nbsp;·&nbsp;
  <a href="https://github.com/GHOST-AKU/wozai/issues">反馈问题</a>
  <br>
  <strong>简体中文</strong> &nbsp;·&nbsp;
  <a href="docs/readme/README.en.md">English</a> &nbsp;·&nbsp;
  <a href="docs/readme/README.ja.md">日本語</a> &nbsp;·&nbsp;
  <a href="docs/readme/README.ko.md">한국어</a>
</p>

<p align="center">
  <a href="https://ko-fi.com/Q0V82CLC7G"><img src="https://ko-fi.com/img/githubbutton_sm.svg" height="20" alt="在 Ko-fi 支持项目"></a>
  <a href="https://liberapay.com/GHOST_AKU/"><img src="https://img.shields.io/badge/Liberapay-Donate-F6C915?logo=liberapay&amp;logoColor=black" height="20" alt="在 Liberapay 支持项目"></a>
  <a href="https://hub.xerj.org/contributors/GHOST-AKU"><img src="https://img.shields.io/badge/XERJ%20Corpus%20Hub-Featured-5865F2" height="20" alt="XERJ Corpus Hub"></a>
</p>

## 界面与安装包

| 选择版本 | 支持平台 | 下载与安装 |
| --- | --- | --- |
| **正式版 0.3.3** | Android、Windows、Linux | [下载安装包](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3) · [各平台截图和校验值](docs/screenshots/0.3.3-preview.4/README.md) |
| **预览版 0.4.0-preview.22** | Android Next（ARM64）、macOS、iPhone、iPad | [下载预览版](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22) · [Apple 安装与签名](docs/releases/native-preview-install.md) |

支持经典蓝牙的设备也可以直接私聊。想和周围的人打招呼，可以试试预览版的「附近」公共聊天。**公共消息对参与者和中继设备可见。**

<details>
<summary>版本号、实验客户端与开发进度</summary>

- 正式版 0.3.3 沿用 `0.3.3-preview.4` / build15 安装包，未重新编译。文件名和应用内仍显示 preview，签名、源码与 SHA-256 均未改变。详见 [0.3.3 发行说明](docs/releases/0.3.3.md)。
- 图中的 [Windows Next](docs/windows-next.md) 是独立的 WinUI 3 实验客户端，使用单独的设备身份和数据目录，可与 Windows 正式版并行安装。Apple 和 [Terminal](terminal/README.zh-CN.md) 仍处于预览阶段。
- 下文介绍 0.4 主线，公开预览包可能尚未包含后续改动。构建来源和校验值以发行页为准。[当前进度](docs/status.md) · [文档导航](docs/README.md) · [源码结构](docs/repository-map.md)

</details>

## 0.4 本轮更新（开发中）

- **「附近」公共聊天**。支持的设备可以直接发现彼此，有条件时通过附近设备多跳转发。聊天显示昵称和时间，顶部人数是本机直接连接的邻居数。公共消息可被参与者和中继读取。
- **Android Next**。会话按日期分组，私聊支持长按回复、转发到草稿、选中文字与本机删除。Emoji 面板可以拖动，照片直接显示在聊天中，发送附件前可确认清单。安全码核验和会话通知也有独立入口。
- **iPhone / iPad**。用 SwiftUI 提供原生会话列表、附件确认、照片预览与已读、长按消息操作。iPhone 从聊天返回时恢复底部导航，宽屏 iPad 可以同时看会话列表和当前聊天。
- **私聊连接**。首次连接仍由接收方确认。Android Next 和 iPhone/iPad 可以在打开已记住的会话时尝试自动重连，并保留尚未发出的草稿。文字和照片的送达、已读各按实际回执显示。
- **桌面与终端**。Windows 还有独立的 WinUI 3 实验界面。Rust Terminal 保留键盘聊天、局域网收发文件、JSON 输出与退出码，可配合本地脚本使用。

「附近」的三设备多跳验证进展见 [#91](https://github.com/GHOST-AKU/wozai/issues/91)。

## 🌱 为什么做「我在」

很多聊天软件默认假设：你有互联网、账号和一台远程服务器。

「我在」尝试另一条路——**如果两个人就在附近，设备为什么不能直接聊天？**

它目前专注于简单、可理解的近距离通信：设备自己发现彼此、用户自己决定是否信任、消息和附件直接在设备之间传输。两台设备明明就在彼此身边嘛。 (｡•̀ᴗ-)✧

## 🏡 「我在」可以用在哪里

- **自己的设备之间传资料**：把文字、照片和文件从手机传到电脑或平板，不必先上传云端，也不要求设备来自同一家厂商。连接同一局域网或热点即可开始。
- **办公室、教室和工作室里的交流**：与同一网络里的同事、同学一对一聊天、交换文档和素材。有线连接路由器的电脑也可以参与，只要网络允许设备互访。
- **没有互联网的临时现场**：在展会、活动现场或户外协作时，利用已有路由器或手动开启的热点建立本地网络。网络不必接入互联网；支持经典蓝牙的客户端也可以尝试蓝牙文字通信。
- **不想注册账号的近距离沟通**：临时交换信息时，直接发现附近设备，由双方决定是否连接、是否记住设备身份，聊天记录和收到的文件保存在各自设备上。
- **终端与脚本工作流**：在 Windows/Linux 终端中聊天、收发文件，或使用 CLI 的 JSON 输出和退出码配合本地脚本。通过 SSH 操作时，发现和连接使用的是远端主机所在的网络。

正式版「我在」面向**设备能直接互访的一对一通信**，不提供跨互联网中继或群聊；0.4 主线的 Android Next、Apple 和 Windows Next 另有实验性公共 Mesh，支持的无线方式随平台而异，见[开发进度](docs/status.md)。它不能替代已有保障的应急通信系统。各平台支持的连接路径和功能不同；Apple 与 Terminal 目前为预览版，具体范围见下方平台说明。

## ✨ 现在能做什么

以下是各端当前已有的功能，具体连接方式和下载范围见平台状态。

支持[已读回执](docs/read-receipts.md)的私聊客户端可在设置中关闭回执。双方启用且协商成功后，实际在前台显示的消息才计入已读。Android Next 和 Apple 主线也支持照片已读。

- **局域网直连**：NSD / mDNS 自动发现，也支持 IP + 端口直连
- **经典蓝牙通信**：使用安全 RFCOMM，可搜索、配对和重连
- **跨平台私聊**：Android、Apple、Windows、Linux 和 Terminal 共用 NIM4 私聊协议，兼容性取决于双方支持的连接方式和能力。
- **文字、图片和文件**：支持图片气泡、应用内查看、最大 10 GiB 的有界流式传输、多选队列、暂停/续传和失败重发
- **自动文件选路**：复用端点热点、尝试临时 P2P、LAN、已有蓝牙；按质量选择 LAN，断路后按检查点继续，气泡显示实际路径
- **保存位置**：Android 可选择文件管理器能访问的接收文件夹；桌面支持原名打开与另存为
- **可信重连**：首次认可设备后记录其长期身份，后续连接验证同一设备
- **送达回执**：对方成功保存消息后确认送达
- **本地记录与草稿**：聊天记录留在设备本地，不依赖云同步
- **五种语言**、浅色 / 深色主题与文字大小设置
- **无账号、无遥测、无云端聊天接口**

## 💻 平台状态

| 平台 | 局域网 | 经典蓝牙 | 文字 | 图片 / 文件 | 状态 |
| --- | --- | --- | --- | --- | --- |
| Android 原版 | ✓ | ✓ | ✓ | ✓ | 0.3.3 正式版 |
| Android Next | ✓ | ✓ | ✓ | ✓ | Compose 预览版，支持「附近」公共 Mesh |
| Windows GUI | ✓ | ✓ | ✓ | ✓ | 正式版 |
| Linux GUI | ✓ | ✓ | ✓ | ✓ | 正式版 |
| macOS / iPhone / iPad | ✓ | — | ✓ | ✓ | SwiftUI 预览版，另支持实验性公共 BLE Mesh |
| Terminal（Windows / Linux x64） | ✓ | — | ✓ | ✓ | TUI/CLI 预览版 |

桌面端均提供自带运行环境的发行包，不要求用户额外安装 Java。Windows 与 Linux 的具体使用和验证范围见 [Windows 说明](docs/windows.md) 与 [Linux 说明](docs/linux.md)。

iOS、iPadOS、macOS 提供 **Swift / SwiftUI 原生预览版**，使用 Apple 系统组件，支持 NIM4 局域网加密文字、文件/图片、设备认可、本地记录和二维码身份核验。Mac 包支持 Intel 与 Apple Silicon；iPhone/iPad 共用一个设备 IPA。当前主线支持 iPhone/iPad 本机头像设置、引用和表情回复、附件发送前确认、照片已读和本地通知。iPhone 从私聊返回时恢复底部导航，宽屏 iPad 并排显示会话清单与聊天。Apple 另有实验性公共 BLE Mesh，参与者和中继均可读取公共消息。真机与性能验收继续见 [Apple 说明](docs/apple.md) 和 [#31](https://github.com/GHOST-AKU/wozai/issues/31)。

**Apple 预览版没有正式分发签名：**Mac 包只有 ad-hoc 临时签名，没有 Developer ID 签名或公证；iPhone/iPad IPA 未签名，不能直接点击安装，需要自行签名侧载。最低系统为 macOS 14、iOS/iPadOS 17。具体安装与免费账号续签步骤见[安装说明](docs/releases/native-preview-install.md)。

## ⌨️ NearbyIM Terminal（预览版）

**NearbyIM Terminal** 是独立 Rust 终端客户端，主命令为 `nearbyim`（Windows：`nearbyim.exe`），同时提供全屏 TUI 和 CLI，运行不依赖 JRE、GUI 或 Android SDK。[下载 Windows/Linux x64 预览包](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3)，解压后运行 `nearbyim`，或 `nearbyim --help` 查看命令。

- 支持 NIM4 身份认可/安全码、LAN 发现/地址直连、文字、历史/草稿、流式文件、队列、暂停/续传及保存回执，也支持头像同步和二维码核验。
- **默认关闭 LAN 监听**，不自动批准未知身份或接收文件。首次 TUI 启动会引导设置；CLI 接口提供 JSON 和退出码，详见 [Terminal 使用说明](terminal/README.zh-CN.md)。
- 已发布 `0.3.3-preview.1` 中 Terminal 内部版本为 `0.1.0-dev`；`0.3.3` 发行页所附的 Terminal 包为 `0.3.3-preview.4`，开发构建跟随仓库的共享版本号。Windows 包无 Authenticode 签名，该发行页的 Terminal 附件仅有 Windows/Linux x64。
- 蓝牙/P2P 等适配与完整验收仍在开发；终端、IME、SSH/tmux、真机互通和性能范围见 [#38](https://github.com/GHOST-AKU/wozai/issues/38)。不替代现有 GUI，0.3.2 正式版附件保持不变。

## 📡 开始聊天

新版 Android Next、iPhone 和 iPad 可以从「聊天」顶部的连接指示图标打开设备发现。「附近」标签直接进入公共聊天。Apple 安装和连接见[预览版说明](docs/releases/native-preview-install.md)，Terminal 操作见[终端使用说明](terminal/README.zh-CN.md)。以下步骤也保留了正式版的入口。

### 局域网

1. 让两台设备连接同一个 Wi-Fi，或让一台设备开启热点。
2. 双方打开「我在」。新版移动端在前台监听，按系统提示授予权限即可。Android 原版、Windows 和 Linux 正式版使用 **附近 → 局域网 → 开启接收**。
3. 一方搜索另一台设备并发起聊天。
4. 首次连接时，接收方确认是否信任该设备。
5. 之后可从历史会话直接尝试重连。

如果自动发现失败，可以使用对方「我的连接」中显示的 IP 地址和端口直连。访客 Wi-Fi、校园网、VPN 或客户端隔离可能阻止设备互访。

### 蓝牙

以下是支持经典蓝牙 RFCOMM 的客户端的私聊步骤。公共 Mesh 使用自己的无线连接，支持的模式因平台而异。

1. 双方打开蓝牙，并在「我在」中选择 **附近 → 蓝牙 → 开启接收**。
2. 被连接方临时允许设备被发现。
3. 另一方搜索设备并发起聊天；首次使用时按系统提示完成配对。
4. 首次认可后，「我在」会记住该设备身份，后续可从历史会话重连。

## 🔐 安全与隐私

从 0.3.2 起，NIM4 私聊使用 **Noise XX / X25519 / 系统 AES-256-GCM / SHA-256** 保护端点间的文字与附件。原有 P-256 设备根身份证明绑定双方身份、Noise 公钥、握手转录与能力，保留既有设备 UUID 和信任记录。新连接建立全新会话，认证、完整性校验或版本失败时关闭连接。

需要注意：

- **「附近」公共消息可被参与者和中继读取**。公共昵称用于显示，不能替代私聊的设备身份核验。
- **已发布 0.3.1 的局域网内容仍是明文**；该版本只有 NIM3 认证与签名，蓝牙另有系统 RFCOMM 链路保护。
- 昵称不等于经过认证的真实身份；首次认可（TOFU）表示接受设备公钥，仍需当面或通过可信渠道核对对方身份。
- 聊天记录与附件仍以未加密内容保存在本机；传输加密不等于磁盘加密。应用关闭系统自动备份。
- 清空聊天记录不会自动取消设备信任，可在设备信息或设置中单独取消信任。

实现有标准向量、跨实现互操作与负向测试；已有部分平台无线实测，正式密码安全审计和完整设备矩阵仍待验收。

## 🧩 NIM 协议与版本

NIM 是「我在 / NearbyIM」在设备之间交换消息与附件的应用层协议标识。它规定消息格式、身份验证、回执和文件传输规则；LAN、蓝牙和 Wi-Fi Direct 是承载路径，不是不同的 NIM 版本。协议版本也不等于应用版本号。

| 协议 | 使用阶段 | 主要能力与安全边界 |
| --- | --- | --- |
| NIM1 | 早期原型 | 基础消息分帧；没有后续版本的设备身份签名与端到端加密。 |
| NIM2 | 0.2.0 起的早期版本 | P-256 设备身份、挑战握手、逐帧签名和防重放；内容仍为明文。[历史格式说明](docs/protocol-v2.md) |
| NIM3 | 0.3.1 正式版 | 扩展二进制附件分块、流控、SHA-256 校验与保存回执；身份签名不等于内容加密。 |
| **NIM4** | **0.3.2 正式版** | **Noise 端到端加密**，保留长期设备根身份，支持安全码核验、流式大文件与持久续传。 |

当前 Android、Apple、Windows、Linux 和 Terminal 的私聊共用 **NIM4**，不会自动回退到 NIM3 或明文。0.3.2 与 0.3.1 不能直接互通，双方均应更新；同为 NIM4 的不同构建也须满足能力校验。协议升级保留旧聊天记录和原有设备根身份，不代表旧客户端仍可连接。

私聊支持文字、图片和文件。「附近」使用独立的 Mesh 协议传递公共短消息。语音、互联网中继和多活动私聊仍在后续计划中。

## 📦 下载与版本说明

当前正式版为 **0.3.3**，使用原 preview.4/build15 二进制，不重新编译。[下载 0.3.3](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3)。最新预发布为 **0.4.0-preview.22**，历史 Apple / Terminal 预发布也保留下载：

- [Android Next / Apple 最新预发布下载](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22)
- [Apple / Terminal 预发布下载](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.3-preview.1)
- [预览版安装、签名与使用说明](docs/releases/native-preview-install.md)
- 预发布附件附有 `SHA256SUMS.txt`、构建来源与许可文件。

- [GitHub Release v0.3.2](https://github.com/GHOST-AKU/wozai/releases/tag/v0.3.2)
- [0.3.2 发布说明](docs/releases/0.3.2.md) · [P2P 稳定性与恢复测试 #23](https://github.com/GHOST-AKU/wozai/issues/23) · [长期内存与性能测试 #9](https://github.com/GHOST-AKU/wozai/issues/9)
- [Android 签名与升级](docs/android-signing.md)
- [Android 真机测试](docs/device-test.md)
- [验证记录](docs/verification.md)
- [性能基线](docs/performance.md)
- [多语言架构](docs/i18n.md)

Android 覆盖安装并保留聊天数据要求新旧 APK 使用相同包名和签名证书。Android Next 与原版分别保存身份、信任和聊天记录。已有重要本地记录时，请先阅读签名与升级说明，不要直接卸载旧版本。

## 🛠️ 从源码构建

### 我在next（Android 实验）

新增独立 `:app-next` 客户端：使用 Kotlin / Jetpack Compose 和 Material 3 重构安卓界面，沿用现有通信内核，可与原版并行安装，数据与身份各自独立。[实现范围、构建方式与验收边界](docs/android-next.md)。已提供 [ARM64 预览安装包](https://github.com/GHOST-AKU/wozai/releases/tag/v0.4.0-preview.22)。当前主线的「附近」支持公共 Mesh、昵称和时间，私聊支持长按消息、引用回复、图片已读和系统会话通知。

Next 的 Gradle 目标为 `:app-next`，例如 `./gradlew :app-next:assembleDebug`。含公共 Mesh 的包还需要构建并嵌入对应 Android 架构的 Rust Core，步骤见 [Android Next 工作流](.github/workflows/android-next.yml)。

### Android

需要 JDK 17、Python 3、Android SDK Platform 36、Build Tools 35.0.0，以及支持 AGP 8.13 的 Android Studio。

```sh
./gradlew :app:assembleDebug :app:lintDebug
```

Windows PowerShell：

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

调试 APK 输出到：

```text
app/build/outputs/apk/debug/app-debug.apk
```

最低支持 Android 8.0 / API 26，targetSdk 为 36。

### 核心验证

无需 Android SDK 即可运行一部分协议、信任和资源检查：

```sh
sh tools/test-i18n.sh
sh tools/test-core.sh
sh tools/test-trust.sh
sh tools/check-source.sh
```

Windows PowerShell：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\test-i18n.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\test-core.ps1
```

这些检查不等同于 Android 完整编译或真实设备验收。完整步骤见 [设备测试说明](docs/device-test.md)。

## 🗂️ 项目结构

| 目录 / 文件 | 作用 |
| --- | --- |
| `app/` | Android 原版与共享 Java 通信内核，包括 NIM4、LAN、RFCOMM、存储与 Android 设备身份 |
| `app-next/` | Android Compose 界面、系统会话通知与移动端 Mesh 适配 |
| `apple/` | SwiftUI 客户端、Swift 通信内核及 Apple BLE 接入 |
| `desktop/`、`windows-next/` | 桌面 GUI、WinUI 3 与 Java 通信桥接 |
| `terminal/`、`mesh/` | 独立 Rust 终端客户端和公共 Mesh Core |
| `i18n/` | 多端共享文案与本地化资源 |
| `tests/` | 不依赖 Android 的通信与信任测试 |
| `docs/` | 平台、发布、安全、测试和性能文档 |

## 🌱 接下来

项目仍在快速开发。当前较重要的方向包括：

- 群聊与多人同时私聊
- 更完整的桌面端蓝牙真机验证
- 更多设备上的覆盖升级与存储兼容验证
- 独立密码学审计与安全体验完善
- 完成无共享接入点的多跳真机验收，记录中继关闭、断线恢复及各无线模式的边界
- 更多语言、无障碍与不同尺寸设备体验

具体进度以 [Issues](https://github.com/GHOST-AKU/wozai/issues) 和仓库提交为准。

## 📄 第三方组件与许可

除另有说明外，本项目源码以 **GNU Affero General Public License v3.0 or later（AGPL-3.0-or-later）** 发布，完整条款见 [LICENSE](LICENSE)。Gradle Wrapper、Google Material 图标、桌面依赖、ICU4J 与 Noto 字体等第三方组件保留各自许可，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

---

**我在。你也在。那就直接聊吧。**\
`( *ˊᵕˋ)✩︎‧₊`

表情按钮支持共享 Unicode 16 / CLDR 47 目录：五语分类与搜索、最近30项和肤色变体。Android 长按查看变体；桌面选中后点“变体”，按 Enter / 双击 / “插入”可连续添加。仅插入光标或选区，不自动发送；不捆绑表情字体/图片。详见[目录、许可与更新说明](i18n/emoji/README.md)。桌面语言设置保存成功后即时刷新；Linux 跟随系统按 LC_ALL → LC_MESSAGES → LANG，手动选择优先。
