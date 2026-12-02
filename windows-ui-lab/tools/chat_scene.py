"""Build identical, deterministic message data for both conversation previews."""
from pathlib import Path

PAIRS = (
    ("你今天有空吗？我想把这两张图一起看一下。", "午休之后可以。我会带上电脑。"),
    ("桌面两个窗口并排时，会话列表还能看到吗？", "可以，我把窄窗口的布局也记下来了。"),
    ("这次把文件和图片分开显示，找照片会方便很多。", "收到。文字上下也留一点空间。"),
    ("传完文件之后我还要往上翻，别自动把我拉回最后一条。", "好，我看完旧消息再点「最新消息」。"),
    ("电脑离线时，我可以先翻看已经保存的记录。", "我们下午在同一个房间，再试一次附近聊天。"),
)


def write_scene(assets: Path):
    rows = []
    for date in range(3, 24):
        rows.append(f"date\t\t11月{date}日")
        for index in range(30):
            left, right = PAIRS[(index + date) % len(PAIRS)]
            rows.extend((f"incoming\t{8 + index // 6:02d}:{index % 6 * 10:02d}\t{left}",
                         f"outgoing\t{8 + index // 6:02d}:{index % 6 * 10 + 1:02d}\t{right}"))
    rows.extend((
        "date\t\t11月24日",
        "incoming\t10:24\t发你看看桌面版的新图标，深色模式下也一起试试。",
        "image\t10:24\t我在 · 图标.png",
        "outgoing\t10:25\t看到了，标题栏的视觉比上一版清爽多了。",
        "file\t10:26\t设计校对.txt",
        "incoming\t10:27\t文件也在这里。晚点我们再从附近发几条消息。",
    ))
    (assets / "history.tsv").write_text("\n".join(rows) + "\n", encoding="utf-8")
    (assets / "设计校对.txt").write_text("我在 · Windows 界面预览\n\n校对亮暗主题、窗口缩放、图片预览。\n", encoding="utf-8")
