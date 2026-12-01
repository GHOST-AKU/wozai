using System;
using System.IO;
using System.Linq;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform.Storage;
using Avalonia.Styling;
using Avalonia.Themes.Fluent;
using Avalonia.Threading;
using Wozai.UiLab;

internal sealed class LabApp : Application
{
    [STAThread]
    public static void Main(string[] args) =>
        AppBuilder.Configure<LabApp>().UsePlatformDetect().StartWithClassicDesktopLifetime(args);

    public override void Initialize()
    {
        Styles.Add(new FluentTheme());
        RequestedThemeVariant = ThemeVariant.Light;
    }

    public override void OnFrameworkInitializationCompleted()
    {
        if (ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop)
            desktop.MainWindow = new LabWindow();
        base.OnFrameworkInitializationCompleted();
    }
}

internal sealed class LabWindow : Window
{
    private static readonly IBrush Ink = Brush.Parse("#17202F");
    private static readonly IBrush Accent = Brush.Parse("#244FD1");
    private static readonly IBrush Neutral = Brush.Parse("#F0F2F6");
    private static readonly IBrush Outgoing = Brush.Parse("#E1EAFE");
    private static readonly IBrush Muted = Brush.Parse("#566274");

    private readonly StackPanel chats = new StackPanel { Spacing = 8 };
    private readonly StackPanel nearby = new StackPanel { Spacing = 8 };
    private readonly ScrollViewer scroll = new ScrollViewer();
    private readonly TextBlock title = Text("林间", 22, true);
    private readonly TextBlock status = Text("聊天样例", 12);
    private readonly TextBox composer;
    private readonly Button chatsButton;
    private readonly Button nearbyButton;
    private readonly Room room;
    private bool inNearby;
    private bool roomReady;
    private bool closed;

    public LabWindow()
    {
        Title = "我在 · Avalonia Native AOT";
        Width = 1080; Height = 720; MinWidth = 800; MinHeight = 520;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        FontFamily = new FontFamily("Segoe UI, Microsoft YaHei UI");
        Background = Brushes.White;
        room = new Room(line => Dispatcher.UIThread.Post(() => OnCore(line)));
        var root = new Grid { ColumnDefinitions = new ColumnDefinitions("245,*") };
        var rail = new DockPanel { Background = Neutral, Margin = new Thickness(0), LastChildFill = true };
        var footer = Text("界面实验 · Avalonia Native AOT", 12);
        footer.Margin = new Thickness(16);
        footer.Foreground = Muted;
        DockPanel.SetDock(footer, Dock.Bottom); rail.Children.Add(footer);
        var nav = new StackPanel { Spacing = 15, Margin = new Thickness(16, 21) };
        nav.Children.Add(Text("我在", 25, true));
        var navButtons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
        chatsButton = Button("聊天", () => Page(false));
        nearbyButton = Button("附近", () => Page(true));
        navButtons.Children.Add(chatsButton); navButtons.Children.Add(nearbyButton);
        nav.Children.Add(navButtons);
        nav.Children.Add(Contact("林", "林间", "文件我也整理好了", true));
        nav.Children.Add(Contact("安", "安宁", "收到，晚点聊", false));
        nav.Children.Add(Contact("W", "我的电脑", "局域网联机", false));
        rail.Children.Add(nav); root.Children.Add(rail);

        var pane = new Grid { RowDefinitions = new RowDefinitions("76,*,70"), Margin = new Thickness(24, 0) };
        Grid.SetColumn(pane, 1);
        status.Foreground = Muted;
        pane.Children.Add(new StackPanel { Spacing = 3, Margin = new Thickness(0, 16, 0, 0), Children = { title, status } });
        Grid.SetRow(scroll, 1);
        scroll.Margin = new Thickness(0, 17, 0, 6);
        pane.Children.Add(scroll);
        var composeBar = new Grid { ColumnDefinitions = new ColumnDefinitions("70,*,77"), VerticalAlignment = VerticalAlignment.Center };
        var attach = Button("附件", Attach);
        composeBar.Children.Add(attach);
        composer = new TextBox { Watermark = "说点什么…", FontSize = 14, Margin = new Thickness(7, 0),
            MinHeight = 39, VerticalContentAlignment = VerticalAlignment.Center };
        composer.KeyDown += (_, e) => { if (e.Key == Key.Enter) { e.Handled = true; Send(); } };
        Grid.SetColumn(composer, 1); composeBar.Children.Add(composer);
        var send = Button("发送", Send);
        send.Background = Accent; send.Foreground = Brushes.White;
        Grid.SetColumn(send, 2); composeBar.Children.Add(send);
        Grid.SetRow(composeBar, 2); pane.Children.Add(composeBar);
        root.Children.Add(pane); Content = root;

        foreach (var line in Room.Scene())
        {
            var row = line.Split('\t', 3);
            if (row.Length == 3) Add(chats, "", row[2], row[1], row[0] == "outgoing", row[0] == "image");
        }
        Add(nearby, "", "附近的消息会经过真实 Rust Mesh。此样包使用本机回环。", "", false, false);
        AddHandler(KeyDownEvent, (_, e) =>
        {
            if (e.KeyModifiers == KeyModifiers.Control && (e.Key == Key.D1 || e.Key == Key.D2))
            { e.Handled = true; Page(e.Key == Key.D2); }
        }, RoutingStrategies.Tunnel);
        Closed += (_, __) => { closed = true; room.Dispose(); };
        Page(false);
    }

    private static TextBlock Text(string text, double size, bool bold = false) =>
        new TextBlock { Text = text, FontSize = size, FontWeight = bold ? FontWeight.SemiBold : FontWeight.Normal,
            Foreground = Ink, TextWrapping = TextWrapping.Wrap };

    private static Button Button(string label, Action command)
    {
        var button = new Button { Content = label, MinWidth = 65, MinHeight = 39, HorizontalContentAlignment = HorizontalAlignment.Center };
        button.Click += (_, __) => command();
        return button;
    }

    private static Border Contact(string mark, string name, string detail, bool selected)
    {
        var header = new StackPanel { Spacing = 2, Children = { Text(name, 14, true), Text(detail, 11) } };
        var label = Text(mark, 14, true);
        label.HorizontalAlignment = HorizontalAlignment.Center; label.VerticalAlignment = VerticalAlignment.Center;
        var avatar = new Border { Background = Outgoing, CornerRadius = new CornerRadius(20), Width = 40, Height = 40, Child = label };
        return new Border { Background = selected ? Brushes.White : Brushes.Transparent, CornerRadius = new CornerRadius(11),
            Padding = new Thickness(8), Child = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 9, Children = { avatar, header } } };
    }

    private void Page(bool showNearby)
    {
        inNearby = showNearby;
        title.Text = showNearby ? "附近" : "林间";
        status.Text = showNearby ? (roomReady ? "本机回环 · 公开消息" : "正在启动本机回环…") : "聊天样例";
        scroll.Content = showNearby ? nearby : chats;
        chatsButton.Background = showNearby ? Neutral : Outgoing;
        nearbyButton.Background = showNearby ? Outgoing : Neutral;
        if (showNearby) room.Open();
        composer.Focus();
    }

    private static void Add(StackPanel page, string author, string body, string time, bool own, bool image)
    {
        var card = new StackPanel { Spacing = 3 };
        if (author.Length > 0) card.Children.Add(Text(author, 12, true));
        if (image) card.Children.Add(new Image { Width = 65, Height = 65, Source = new Bitmap(Room.Asset("wozai.png")),
            HorizontalAlignment = HorizontalAlignment.Left });
        card.Children.Add(Text(body, 14));
        if (time.Length > 0)
        {
            var stamp = Text(time, 10);
            stamp.Foreground = Muted;
            card.Children.Add(stamp);
        }
        page.Children.Add(new Border { MaxWidth = 460, Background = own ? Outgoing : Neutral, Child = card,
            HorizontalAlignment = own ? HorizontalAlignment.Right : HorizontalAlignment.Left,
            CornerRadius = new CornerRadius(13), Padding = new Thickness(13, 8) });
    }

    private void OnCore(string line)
    {
        if (closed) return;
        if (line.StartsWith("Nearby · ", StringComparison.Ordinal))
        {
            roomReady = true;
            if (inNearby) status.Text = "本机回环 · 公开消息";
            Room.Observed("ready");
        }
        else if (Room.ParseMessage(line, out var author, out var body))
        {
            Add(nearby, author, body, DateTime.Now.ToString("HH:mm"), false, false);
            if (inNearby) scroll.ScrollToEnd();
            Room.Observed("received|" + body);
        }
        else if (inNearby && (line.StartsWith("Core", StringComparison.Ordinal) || line.StartsWith("Nearby:", StringComparison.Ordinal)))
            status.Text = line;
    }

    private void Send()
    {
        var text = (composer.Text ?? "").Trim();
        if (text.Length == 0) return;
        if (inNearby && !room.Send(text)) { status.Text = "消息未排队 · 文字保留在输入框"; return; }
        Add(inNearby ? nearby : chats, "", text, DateTime.Now.ToString("HH:mm"), true, false);
        composer.Clear(); composer.Focus(); scroll.ScrollToEnd();
    }

    private async void Attach()
    {
        if (inNearby) { status.Text = "附近支持公开文字"; return; }
        var files = await StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions { Title = "选择一份文件", AllowMultiple = false });
        var file = files.FirstOrDefault();
        if (file != null) Add(chats, "", file.Name, "选择文件 · 本机预览", true, false);
    }
}
