"""Assemble a checksum-verified release from successful Windows CI outputs."""
import hashlib
import json
from pathlib import Path
import shutil
import sys
import zipfile

from PIL import Image, ImageDraw, ImageFont

source, actual_commit, run = sys.argv[1:]
work = Path(source)
release = work.parent / "release"
release.mkdir(exist_ok=True)
results = {
    "wpf48": "WPF 4.8",
    "wpf-mica": "WPF 4.8 + Mica",
    "wpf-ui": "WPF 4.8 + WPF UI",
    "wpf-material": "WPF 4.8 + Material Design 3",
    "win32": "Win32 + Direct2D",
    "winforms": "WinForms 4.8",
    "wpf-net10": ".NET 10 + WPF UI",
    "avalonia-aot": "Avalonia Native AOT",
    "qt-widgets": "Qt Widgets",
    "qt-quick": "Qt Quick / QML",
    "electron": "Electron",
}

def digest(file):
    with file.open("rb") as fd:
        return hashlib.file_digest(fd, "sha256").hexdigest()

def mb(size):
    return f"{size / 1_000_000:.2f}"

def size_cells(package):
    return f"{mb(package['download_bytes'])} | {mb(package['installed_bytes'])}"

def require(condition, message):
    if not condition:
        raise RuntimeError(message)

tag = "v0.4.0-preview.22.windows-ui-lab.1"
project = "https://github.com/GHOST-AKU/wozai"
base_url = f"{project}/releases/download/{tag}"
logs_url = f"{project}/actions/runs/{run}"
reports = {}
proofs = []
payloads = []
for variant in results:
    directory = work / variant
    record = json.loads((directory / "report.json").read_text("utf-8"))
    require(record["variant"] == variant, f"Report lane name mismatch: {variant}")
    require(record["source_commit"] == actual_commit, f"Report source mismatch: {variant}")
    require(record["smoke"]["status"] == "passed", f"Smoke failed: {variant}")
    require(record["smoke"]["outbound_text_and_sender"] and record["smoke"]["incoming_text_in_window"],
            f"Loopback evidence absent: {variant}")
    reports[variant] = record
    for kind, item in (("portable", record["portable"]), ("installer", record.get("installer"))):
        if not item or not item["included"]:
            continue
        file = (directory / item["filename"])
        require(file.is_file() and file.stat().st_size == item["download_bytes"] and
                digest(file) == item["sha256"], f"Package integrity mismatch: {file.name}")
        require(file.stat().st_size <= 30_000_000 and item["installed_bytes"] <= 30_000_000,
                f"Package crosses the 30 MB threshold: {file.name}")
        if kind == "portable":
            with zipfile.ZipFile(file) as bundle:
                require(bundle.testzip() is None, f"Damaged bundle: {file.name}")
                require(sum(item.file_size for item in bundle.infolist()) == item["installed_bytes"],
                        f"ZIP unpacked size mismatch: {file.name}")
        else:
            require(item["smoke"]["status"] == "passed", f"Installer smoke failed: {file.name}")
        shutil.copy2(file, release / file.name)
        payloads.append(file.name)
    for file in ("report.json", "chat.png", "nearby.png", "observed.txt", "peer.log"):
        proof = directory / file
        require(proof.is_file(), f"Missing Windows evidence: {proof}")
        proofs.append(proof)

require(len({r["core_sha256"] for r in reports.values()}) == 1, "Variants used different Mesh cores")
require(len({r["core_installed_bytes"] for r in reports.values()}) == 1, "Core file sizes varied across variants")
core_size = mb(reports["wpf48"]["core_installed_bytes"])
setup = reports["wpf48"]["installer"]
proofs.extend(work / "wpf48" / "installed" / file for file in ("chat.png", "nearby.png", "observed.txt", "peer.log"))
control = json.loads(Path(__file__).with_name("winui-control.json").read_text("utf-8"))
require(control["sha256"] == "b60221c7832a2dddd985695337c04ccce8f5439c057a83dbc1bde79b1dae83c4",
        "Unexpected existing WinUI control digest")
old_size = control["download_bytes"]
old_total = control["installed_bytes"]
old_kernel = control["kernel_installed_bytes"]

def table():
    lines = ["| Windows x64 方案 | 下载 MB | 程序目录 MB | 下载样包 |",
             "|---|---:|---:|---|"]
    for variant, label in results.items():
        package = reports[variant]["portable"]
        link = f"[便携版]({base_url}/{package['filename']})" if package["included"] else "见测试证据"
        lines.append(f"| {label} | {size_cells(package)} | {link} |")
    lines.append(f"| WPF 4.8 安装器 | {size_cells(setup)} | [安装程序]({base_url}/{setup['filename']}) |")
    lines.append(f"| WinUI 3 · 现有 0.4 产品对照 | {mb(old_size)} | {mb(old_total)} | 既有构建 |")
    return "\n".join(lines)

archive = "Windows-UI-Lab-Evidence.zip"
gallery = "Windows-UI-Lab-Comparison.png"
checksums = "SHA256SUMS.txt"
notes = f"""## 我在 Windows UI 特别预览

这套 Windows x64 样包对比 11 种界面实现。每个样包包括同一套聊天样例和同一个 {core_size} MB 的 Rust Terminal 核心。既有 WinUI 3 产品包作为历史对照。

**直接安装**　WPF 4.8 安装器下载 **{mb(setup['download_bytes'])} MB**，安装后应用目录合计 **{mb(setup['installed_bytes'])} MB**。适用 Windows 10 2004 或更新的 x64 Windows，使用系统自带的 .NET Framework 4.8。安装器使用独立目录，支持单独卸载。[下载安装器]({base_url}/{setup['filename']})

{table()}

1 MB 等于 1,000,000 字节。程序目录按文件字节数合计，包含该方案携带的运行时、核心和许可。安装器一行还包含卸载程序。便携 ZIP 的分发门槛是下载和解包后均不超过 30 MB。

当前 WinUI 3 对照为 0.4.0-preview.22，程序目录中 Java 内核及其依赖占 **{mb(old_kernel)} MB**，其余文件占 **{mb(old_total - old_kernel)} MB**。该包仍要求系统有 .NET 8 x64 Runtime（Microsoft.NETCore.App），表中的体积还需另计该运行时。它是已有客户端，功能范围和架构与本次样包有差异。[既有 WinUI 3 构建]({project}/actions/runs/46462152450)

## 实际验证

11 个新方案都在 Windows runner 拉起真实窗口。测试通过键盘从聊天切换到「附近」，粘贴并发送中文消息。第二个 Mesh 进程核对发送者昵称和完整消息，再回发中文，UI 将回发内容加入时间线。同时保存两页的实际截图。WPF 安装包还在空目录上执行了安装、相同的收发测试以及卸载。Mica 通过 Windows DWM 请求原生背景，显示效果取决于系统与桌面环境。Win32 的回归还根据真实原生按钮的位置检查首屏和「附近」的截图。旧实现的首屏遮挡触发了失败测试，修复后同一检查通过。[修复前的失败记录](https://github.com/GHOST-AKU/wozai/actions/runs/46645430068/job/142636466500)

证据附有每台 runner 的单次启动记录。滚动帧率、长期内存和输入延迟尚未测量。

私聊、图片与附件展示使用样例。Mesh 实测只走本机回环，明确关闭局域网发现。蓝牙、跨设备中继、生产私聊及旧数据迁移需要正式客户端的验收。样包为未签名的独立预览。

[全部实际截图和测试记录]({base_url}/{archive}) · [界面截图总览]({base_url}/{gallery}) · [SHA-256 校验]({base_url}/{checksums}) · [Windows 构建与测试]({logs_url}) · [实验源码]({project}/tree/{actual_commit}/windows-ui-lab)

## English summary

This standalone Windows x64 prerelease compares 11 UI implementations using the same conversation fixture and Rust core. All 11 opened real windows on a Windows runner and passed two-way Chinese Mesh text over localhost. The WPF 4.8 installer was installed, exercised and uninstalled. Portable builds fitting both 30 MB limits are included. Private chat and attachments are fixtures. The unsigned lab uses disposable profiles.
"""
(work.parent / "release-notes.md").write_text(notes, encoding="utf-8")
with zipfile.ZipFile(release / archive, "w", zipfile.ZIP_DEFLATED) as evidence:
    evidence.writestr("README.md", notes)
    evidence.writestr("winui-control.json", json.dumps(control, ensure_ascii=False, indent=2))
    for proof in proofs:
        evidence.write(proof, proof.relative_to(work).as_posix())

font_dir = Path("/usr/share/fonts/truetype/dejavu")
title_font = ImageFont.truetype(str(font_dir / "DejaVuSans-Bold.ttf"), 19)
subtitle_font = ImageFont.truetype(str(font_dir / "DejaVuSans.ttf"), 14)
tile_width, tile_height = 476, 370
grid = Image.new("RGB", (3 * tile_width + 30, 4 * tile_height + 30), "#eef1f6")
draw = ImageDraw.Draw(grid)
for index, (variant, label) in enumerate(results.items()):
    x, y = 15 + index % 3 * tile_width, 15 + index // 3 * tile_height
    draw.rounded_rectangle((x, y, x + tile_width - 12, y + tile_height - 12), radius=12, fill="#ffffff")
    draw.text((x + 11, y + 9), label, fill="#17202f", font=title_font)
    package = reports[variant]["portable"]
    draw.text((x + 12, y + 36), f"{mb(package['download_bytes'])} MB download   •   {mb(package['installed_bytes'])} MB unpacked",
              fill="#566274", font=subtitle_font)
    with Image.open(work / variant / "chat.png") as screenshot:
        screenshot.thumbnail((tile_width - 34, tile_height - 68), Image.Resampling.LANCZOS)
        grid.paste(screenshot.convert("RGB"), (x + 12, y + 56))

grid.save(release / gallery, optimize=True)
payloads.extend((archive, gallery))
(release / checksums).write_text("".join(f"{digest(release / file)}  {file}\n" for file in sorted(payloads)), "ascii")
print(table())
print(f"\nVerified {len(payloads)} release assets against the source build. WPF install/uninstall and {len(results)} GUI smoke tests passed.")
