# 我在 · Windows UI 特别预览

这是界面和包体对比实验。每种界面使用同一组聊天样例和独立的 Rust Mesh 核心。私聊、附件和图片使用样例数据。“附近”可在同一台电脑上的两个进程间收发真实 Mesh 消息，程序只监听 127.0.0.1，不发起局域网发现。

打开 `WozaiUiLab.exe`，Windows x64，版本 10 2004 或更新。Ctrl+1 切换聊天，Ctrl+2 切换附近。Enter 发送。WPF 安装器使用自己的应用目录，实验结束后可单独卸载。下载不含生产数据，也无需迁移现有账户。

This lab compares Windows UI implementations. Chats, attachments and the image are fixtures. Nearby exchanges actual Mesh messages over localhost with LAN discovery disabled. Each run uses a disposable profile. The packages are unsigned previews. See the GitHub release notes for measured Windows evidence.

Project source, build and notices are available at https://github.com/GHOST-AKU/wozai/tree/experiment/windows-ui-comparison/windows-ui-lab

## HandyControl 与 Slint 聊天预览

两个便携版各有一套聊天界面，使用同一份 1,287 行带日期分组的中文历史，含可点开查看的图片和文件卡片。可以搜索和切换会话、切换深色主题、选取本机附件，并在窄窗口收起会话栏。

- **HandyControl** 使用 .NET Framework 4.8、HandyControl 气泡、搜索框及图片查看器。附近使用包内的 Terminal 进程。
- **Slint** 使用 Fluent 控件和软件渲染，在同一进程中运行共享 Rust Mesh，Terminal 仅作为 CI 中的对端。

打开 `WozaiUiLab.exe`。Ctrl+1 回到聊天，Ctrl+2 打开附近，Ctrl+F 搜索，Ctrl+D 切换亮暗。私聊与附件是本机交互样例。两个实现的附近均只走 127.0.0.1，使用临时身份。

Windows CI 保存窗口截图、回环收发记录、ZIP 与解包体积，以及从滚轮输入到检测到滚动的单次采样。该采样包含轮询开销，无法代表绘制帧率。CI 通过剪贴板输入中文，输入法组合态需另行实测。
