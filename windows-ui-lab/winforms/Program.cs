using System;
using System.Drawing;
using System.IO;
using System.Windows.Forms;

namespace Wozai.UiLab
{
    internal sealed class LabForm : Form
    {
        private static readonly Color Ink = Color.FromArgb(23, 32, 47);
        private static readonly Color Accent = Color.FromArgb(36, 79, 209);
        private static readonly Color Neutral = Color.FromArgb(240, 242, 246);
        private static readonly Color BubbleBlue = Color.FromArgb(225, 234, 254);
        private readonly Label title;
        private readonly Label status;
        private readonly TextBox composer;
        private readonly FlowLayoutPanel timeline;
        private readonly Room room;
        private readonly System.Collections.Generic.List<Control> chats = new System.Collections.Generic.List<Control>();
        private readonly System.Collections.Generic.List<Control> nearby = new System.Collections.Generic.List<Control>();
        private readonly Button chatsButton;
        private readonly Button nearbyButton;
        private bool inNearby;
        private bool roomReady;

        [STAThread]
        private static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new LabForm());
        }

        private LabForm()
        {
            Text = "我在 · WinForms";
            Size = new Size(1080, 720);
            MinimumSize = new Size(790, 500);
            StartPosition = FormStartPosition.CenterScreen;
            Font = new Font("Segoe UI", 10);
            ForeColor = Ink;
            BackColor = Color.White;
            KeyPreview = true;
            room = new Room(line => { if (IsHandleCreated && !IsDisposed) BeginInvoke(new Action(() => OnCore(line))); });
            var root = Grid(2, 1);
            root.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 242));
            root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            var rail = Grid(1, 6);
            rail.BackColor = Neutral;
            rail.Padding = new Padding(15, 16, 15, 0);
            rail.RowStyles.Add(new RowStyle(SizeType.Absolute, 48));
            rail.RowStyles.Add(new RowStyle(SizeType.Absolute, 54));
            for (var i = 0; i < 3; ++i) rail.RowStyles.Add(new RowStyle(SizeType.Absolute, 56));
            rail.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            rail.Controls.Add(Label("我在", 21, true), 0, 0);
            var nav = Grid(2, 1);
            nav.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
            nav.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
            chatsButton = Button("聊天", false, () => Page(false));
            nearbyButton = Button("附近", false, () => Page(true));
            nearbyButton.AccessibleName = "附近";
            nav.Controls.Add(chatsButton, 0, 0); nav.Controls.Add(nearbyButton, 1, 0);
            rail.Controls.Add(nav, 0, 1);
            rail.Controls.Add(Contact("林间", "文件我也整理好了", true), 0, 2);
            rail.Controls.Add(Contact("安宁", "收到，晚点聊", false), 0, 3);
            rail.Controls.Add(Contact("我的电脑", "局域网联机", false), 0, 4);
            var footnote = Label("界面实验 · WinForms", 9);
            footnote.TextAlign = ContentAlignment.BottomLeft;
            footnote.Padding = new Padding(0, 0, 0, 13);
            rail.Controls.Add(footnote, 0, 5);
            root.Controls.Add(rail, 0, 0);
            var content = Grid(1, 3);
            content.Padding = new Padding(23, 14, 23, 13);
            content.RowStyles.Add(new RowStyle(SizeType.Absolute, 73));
            content.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            content.RowStyles.Add(new RowStyle(SizeType.Absolute, 53));
            var header = Grid(1, 2);
            header.RowStyles.Add(new RowStyle(SizeType.Absolute, 38));
            header.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            title = Label("林间", 18, true);
            status = Label("聊天样例", 10);
            status.ForeColor = Color.FromArgb(86, 98, 116);
            header.Controls.Add(title, 0, 0);
            header.Controls.Add(status, 0, 1);
            content.Controls.Add(header, 0, 0);
            timeline = new FlowLayoutPanel { Dock = DockStyle.Fill, AutoScroll = true, WrapContents = false,
                FlowDirection = FlowDirection.TopDown, BackColor = Color.White };
            timeline.SizeChanged += (_, __) => ResizeRows();
            content.Controls.Add(timeline, 0, 1);

            var footer = Grid(3, 1);
            footer.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 76));
            footer.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            footer.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 80));
            footer.Controls.Add(Button("附件", false, Attach), 0, 0);
            composer = new TextBox { Dock = DockStyle.Fill, Margin = new Padding(8, 10, 8, 3), Font = new Font("Segoe UI", 13), AccessibleName = "消息" };
            composer.KeyDown += (_, e) =>
            {
                if (e.KeyCode == Keys.Enter) { e.SuppressKeyPress = true; Send(); }
            };
            footer.Controls.Add(composer, 1, 0);
            footer.Controls.Add(Button("发送", true, Send), 2, 0);
            content.Controls.Add(footer, 0, 2);
            root.Controls.Add(content, 1, 0);
            Controls.Add(root);
            foreach (var line in Room.Scene())
            {
                var parts = line.Split(new[] { '\t' }, 3);
                if (parts.Length == 3) chats.Add(Row("", parts[2], parts[1], parts[0] == "outgoing", parts[0] == "image"));
            }
            nearby.Add(Row("", "附近的消息会经过真实 Rust Mesh。此样包使用本机回环。", "", false, false));
            KeyDown += (_, e) =>
            {
                if (e.Control && (e.KeyCode == Keys.D1 || e.KeyCode == Keys.D2))
                { e.SuppressKeyPress = true; Page(e.KeyCode == Keys.D2); }
            };
            FormClosed += (_, __) => room.Dispose();
            Page(false);
        }

        private void Page(bool showNearby)
        {
            inNearby = showNearby;
            title.Text = showNearby ? "附近" : "林间";
            status.Text = showNearby ? (roomReady ? "本机回环 · 公开消息" : "正在启动本机回环…") : "聊天样例";
            chatsButton.BackColor = showNearby ? Neutral : BubbleBlue;
            nearbyButton.BackColor = showNearby ? BubbleBlue : Neutral;
            timeline.SuspendLayout();
            timeline.Controls.Clear();
            timeline.Controls.AddRange((showNearby ? nearby : chats).ToArray());
            ResizeRows();
            timeline.ResumeLayout();
            if (showNearby) room.Open();
            composer.Focus();
        }

        private void ResizeRows()
        {
            foreach (Control row in timeline.Controls)
            {
                row.Width = Math.Max(320, timeline.ClientSize.Width - 23);
                var bubble = row.Controls[0];
                bubble.Left = (bool)row.Tag ? row.Width - bubble.Width : 0;
            }
        }

        private static TableLayoutPanel Grid(int columns, int rows) =>
            new TableLayoutPanel { ColumnCount = columns, RowCount = rows, Dock = DockStyle.Fill, Margin = Padding.Empty };

        private static Label Label(string text, float size, bool bold = false) =>
            new Label { Text = text, ForeColor = Ink, Font = new Font("Segoe UI", size, bold ? FontStyle.Bold : FontStyle.Regular),
                Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft };

        private static Button Button(string text, bool primary, Action click)
        {
            var button = new Button { Text = text, Dock = DockStyle.Fill, Margin = new Padding(1, 5, 4, 7), FlatStyle = FlatStyle.Flat,
                BackColor = primary ? Accent : Neutral, ForeColor = primary ? Color.White : Ink, Cursor = Cursors.Hand };
            button.FlatAppearance.BorderSize = 0;
            button.Click += (_, __) => click();
            return button;
        }

        private static Control Contact(string name, string text, bool active)
        {
            var card = Grid(1, 2);
            card.BackColor = active ? Color.White : Neutral;
            card.Padding = new Padding(9, 0, 0, 0);
            card.RowStyles.Add(new RowStyle(SizeType.Percent, 55));
            card.RowStyles.Add(new RowStyle(SizeType.Percent, 45));
            card.Controls.Add(Label(name, 10, true), 0, 0);
            card.Controls.Add(Label(text, 8.5f), 0, 1);
            return card;
        }

        private static Control Row(string author, string body, string stamp, bool own, bool image)
        {
            var words = (author.Length > 0 ? author + "\n" : "") + body + (stamp.Length > 0 ? "\n" + stamp : "");
            var width = Math.Min(450, Math.Max(190, TextRenderer.MeasureText(body, SystemFonts.MessageBoxFont).Width + 40));
            var row = new Panel { Height = image ? 111 : author.Length > 0 ? 74 : 65, Width = 710, Tag = own, Margin = Padding.Empty };
            var box = new Panel { Width = width, Height = row.Height - 7, BackColor = own ? BubbleBlue : Neutral };
            box.Controls.Add(new Label { Text = words, Font = new Font("Segoe UI", 9.5f), ForeColor = Ink,
                Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft, Padding = new Padding(11, 5, 8, 5) });
            if (image)
            {
                var preview = new PictureBox { ImageLocation = Room.Asset("wozai.png"), SizeMode = PictureBoxSizeMode.Zoom, Dock = DockStyle.Top, Height = 55 };
                box.Controls.Add(preview);
            }
            row.Controls.Add(box);
            return row;
        }

        private void Append(bool roomMessage, Control row)
        {
            (roomMessage ? nearby : chats).Add(row);
            if (roomMessage != inNearby) return;
            timeline.Controls.Add(row);
            ResizeRows();
            timeline.ScrollControlIntoView(row);
        }

        private void OnCore(string line)
        {
            if (line.StartsWith("Nearby · ", StringComparison.Ordinal))
            {
                roomReady = true;
                if (inNearby) status.Text = "本机回环 · 公开消息";
                Room.Observed("ready");
            }
            else if (Room.ParseMessage(line, out var author, out var body))
            {
                Append(true, Row(author, body, DateTime.Now.ToString("HH:mm"), false, false));
                Room.Observed("received|" + body);
            }
            else if (inNearby && (line.StartsWith("Core", StringComparison.Ordinal) || line.StartsWith("Nearby:", StringComparison.Ordinal)))
                status.Text = line;
        }

        private void Send()
        {
            var body = composer.Text.Trim();
            if (body.Length == 0) return;
            if (inNearby && !room.Send(body)) { status.Text = "消息未排队 · 文字保留在输入框"; return; }
            Append(inNearby, Row("", body, DateTime.Now.ToString("HH:mm"), true, false));
            composer.Clear(); composer.Focus();
        }

        private void Attach()
        {
            if (inNearby) { status.Text = "附近支持公开文字"; return; }
            using (var dialog = new OpenFileDialog())
                if (dialog.ShowDialog(this) == DialogResult.OK)
                    Append(false, Row("", Path.GetFileName(dialog.FileName), "选择文件 · 本机预览", true, false));
        }
    }
}
