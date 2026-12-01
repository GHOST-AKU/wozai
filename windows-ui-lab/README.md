# 我在 · Windows UI 特别预览

这是界面和包体对比实验。每种界面使用同一组聊天样例和独立的 Rust Mesh 核心。私聊、附件和图片使用样例数据。“附近”可在同一台电脑上的两个进程间收发真实 Mesh 消息，程序只监听 127.0.0.1，不发起局域网发现。

打开 `WozaiUiLab.exe`，Windows x64，版本 10 2004 或更新。Ctrl+1 切换聊天，Ctrl+2 切换附近。Enter 发送。WPF 安装器使用自己的应用目录，实验结束后可单独卸载。下载不含生产数据，也无需迁移现有账户。

This lab compares Windows UI implementations. Chats, attachments and the image are fixtures. Nearby exchanges actual Mesh messages over localhost with LAN discovery disabled. Each run uses a disposable profile. The packages are unsigned previews. See the GitHub release notes for measured Windows evidence.

Project source, build and notices are available at https://github.com/GHOST-AKU/wozai/tree/experiment/windows-ui-comparison/windows-ui-lab
