using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Microsoft.Win32;

namespace Wozai.UiLab
{
    internal sealed class LabWindow : Window
    {
#if WPF_NET10
        private const string Variant = "WPF UI · .NET 10";
#elif WPF_UI
        private const string Variant = "WPF UI · Fluent";
#elif MATERIAL
        private const string Variant = "WPF · Material 3";
#elif MICA
        private const string Variant = "WPF · Mica";
#else
        private const string Variant = "WPF";
#endif

        private readonly Brush ink = ColorBrush("#17202F");
        private readonly Brush muted = ColorBrush("#566274");
#if MATERIAL
        private readonly Brush accent = ColorBrush("#6750A4");
        private readonly Brush outgoing = ColorBrush("#EBE0FD");
#else
        private readonly Brush accent = ColorBrush("#244FD1");
        private readonly Brush outgoing = ColorBrush("#E1EAFE");
#endif
        private readonly Brush neutral = ColorBrush("#F0F2F6");
        private readonly StackPanel messages = new StackPanel();
        private readonly StackPanel nearbyMessages = new StackPanel();
        private readonly ScrollViewer scroll = new ScrollViewer { VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        private readonly TextBlock title;
        private readonly TextBlock status;
        private readonly TextBox composer;
        private readonly Button chats;
        private readonly Button nearby;
        private readonly Room room;
        private bool inNearby;
        private bool roomReady;
        private bool closing;

        [STAThread]
        private static void Main()
        {
            var app = new Application();
#if WPF_UI
            app.Resources.MergedDictionaries.Add(new Wpf.Ui.Markup.ThemesDictionary());
            app.Resources.MergedDictionaries.Add(new Wpf.Ui.Markup.ControlsDictionary());
#elif MATERIAL
            app.Resources.MergedDictionaries.Add(new MaterialDesignThemes.Wpf.BundledTheme {
                BaseTheme = MaterialDesignThemes.Wpf.BaseTheme.Light,
                PrimaryColor = MaterialDesignColors.PrimaryColor.DeepPurple,
                SecondaryColor = MaterialDesignColors.SecondaryColor.Teal
            });
            app.Resources.MergedDictionaries.Add(new ResourceDictionary {
                Source = new Uri("pack://application:,,,/MaterialDesignThemes.Wpf;component/Themes/MaterialDesign3.Defaults.xaml")
            });
#endif
            app.Run(new LabWindow());
        }

        private LabWindow()
        {
            Title = "我在 · " + Variant;
            Width = 1080; Height = 720; MinWidth = 800; MinHeight = 520;
            WindowStartupLocation = WindowStartupLocation.CenterScreen;
            FontFamily = new FontFamily("Segoe UI, Microsoft YaHei UI");
            Background = Brushes.White;
            room = new Room(line => { if (!closing) Dispatcher.BeginInvoke(new Action(() => CoreLine(line))); });

            var root = new Grid();
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(250) });
            root.ColumnDefinitions.Add(new ColumnDefinition());
            var sidebar = new DockPanel { Background = neutral, LastChildFill = true };
            var nav = new StackPanel { Margin = new Thickness(16, 20, 16, 0) };
            nav.Children.Add(Text("我在", 25, true));
            var destinations = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 18, 0, 18) };
            chats = ActionButton("聊天", false, () => Page(false));
            nearby = ActionButton("附近", false, () => Page(true));
            AutomationProperties.SetAutomationId(nearby, "Nearby");
            destinations.Children.Add(chats);
            destinations.Children.Add(nearby);
            nav.Children.Add(destinations);
            nav.Children.Add(Contact("林", "林间", "文件我也整理好了", true));
            nav.Children.Add(Contact("安", "安宁", "收到，晚点聊", false));
            nav.Children.Add(Contact("W", "我的电脑", "局域网联机", false));
            var note = Text("界面实验 · " + Variant, 12);
            note.Foreground = muted;
            note.Margin = new Thickness(16);
            DockPanel.SetDock(note, Dock.Bottom);
            sidebar.Children.Add(note);
            sidebar.Children.Add(nav);
            root.Children.Add(sidebar);

            var body = new DockPanel { LastChildFill = true };
            Grid.SetColumn(body, 1);
            var heading = new StackPanel();
            title = Text("林间", 22, true);
            status = Text("聊天样例", 12);
            status.Foreground = muted;
            heading.Children.Add(title); heading.Children.Add(status);
            var top = new Border { BorderBrush = neutral, BorderThickness = new Thickness(0, 0, 0, 1), Padding = new Thickness(26, 17, 20, 13), Child = heading };
            DockPanel.SetDock(top, Dock.Top);
            body.Children.Add(top);

            var composeBar = new DockPanel { LastChildFill = true };
            var send = ActionButton("发送", true, Send);
            AutomationProperties.SetAutomationId(send, "Send");
            var attach = ActionButton("附件", false, Attach);
            DockPanel.SetDock(send, Dock.Right); DockPanel.SetDock(attach, Dock.Left);
            composeBar.Children.Add(send); composeBar.Children.Add(attach);
            composer = new TextBox { Padding = new Thickness(12, 7, 12, 7), MinHeight = 40,
                VerticalContentAlignment = VerticalAlignment.Center, Margin = new Thickness(8, 0, 8, 0), FontSize = 14 };
            AutomationProperties.SetName(composer, "消息");
            AutomationProperties.SetAutomationId(composer, "Compose");
            composer.KeyDown += (_, e) => { if (e.Key == Key.Enter) { e.Handled = true; Send(); } };
            composeBar.Children.Add(composer);
            var footer = new Border { BorderBrush = neutral, BorderThickness = new Thickness(0, 1, 0, 0), Padding = new Thickness(17, 12, 18, 12), Child = composeBar };
            DockPanel.SetDock(footer, Dock.Bottom);
            body.Children.Add(footer);
            scroll.Padding = new Thickness(26, 14, 26, 12);
            body.Children.Add(scroll);
            root.Children.Add(body);
            Content = root;

            foreach (var line in Room.Scene())
            {
                var items = line.Split(new[] { '\t' }, 3);
                if (items.Length == 3)
                    Bubble(messages, "", items[2], items[1], items[0] == "outgoing", items[0] == "image");
            }
            Bubble(nearbyMessages, "", "附近的消息会经过真实 Rust Mesh。此样包使用本机回环。", "", false, false);
            PreviewKeyDown += (_, e) =>
            {
                if (Keyboard.Modifiers == ModifierKeys.Control && (e.Key == Key.D1 || e.Key == Key.D2))
                { e.Handled = true; Page(e.Key == Key.D2); }
            };
            Closed += (_, __) => { closing = true; room.Dispose(); };
#if MICA
            SourceInitialized += (_, __) => ApplyMica(sidebar);
#endif
            Page(false);
        }

        private void Page(bool showNearby)
        {
            inNearby = showNearby;
            title.Text = showNearby ? "附近" : "林间";
            status.Text = showNearby ? (roomReady ? "本机回环 · 公开消息" : "正在启动本机回环…") : "聊天样例";
            scroll.Content = showNearby ? nearbyMessages : messages;
            chats.Background = showNearby ? Brushes.Transparent : outgoing;
            nearby.Background = showNearby ? outgoing : Brushes.Transparent;
            if (showNearby) room.Open();
            composer.Focus();
        }

        private void CoreLine(string line)
        {
            if (closing) return;
            if (line.StartsWith("Nearby · ", StringComparison.Ordinal))
            {
                roomReady = true;
                if (inNearby) status.Text = "本机回环 · 公开消息";
                Room.Observed("ready");
            }
            else if (Room.ParseMessage(line, out var author, out var text))
            {
                Bubble(nearbyMessages, author, text, DateTime.Now.ToString("HH:mm"), false, false);
                if (inNearby) scroll.ScrollToEnd();
                Room.Observed("received|" + text);
            }
            else if (inNearby && (line.StartsWith("Core", StringComparison.Ordinal) || line.StartsWith("Nearby:", StringComparison.Ordinal)))
            {
                status.Text = line;
            }
        }

        private void Send()
        {
            var text = composer.Text.Trim();
            if (text.Length == 0) return;
            if (inNearby && !room.Send(text)) { status.Text = "消息未排队 · 文字保留在输入框"; return; }
            Bubble(inNearby ? nearbyMessages : messages, "", text, DateTime.Now.ToString("HH:mm"), true, false);
            composer.Clear();
            scroll.ScrollToEnd();
            composer.Focus();
        }

        private void Attach()
        {
            if (inNearby) { status.Text = "附近支持公开文字"; return; }
            var dialog = new OpenFileDialog { Title = "选择一份文件" };
            if (dialog.ShowDialog(this) == true)
                Bubble(messages, "", Path.GetFileName(dialog.FileName), "选择文件 · 本机预览", true, false);
        }

        private FrameworkElement Contact(string initial, string name, string summary, bool active)
        {
            var row = new StackPanel { Orientation = Orientation.Horizontal };
            var avatarText = Text(initial, 16, true);
            avatarText.HorizontalAlignment = HorizontalAlignment.Center;
            avatarText.VerticalAlignment = VerticalAlignment.Center;
            var avatar = new Border { Background = outgoing, CornerRadius = new CornerRadius(21), Width = 40, Height = 40, Child = avatarText, Margin = new Thickness(0, 0, 11, 0) };
            row.Children.Add(avatar);
            var labels = new StackPanel();
            labels.Children.Add(Text(name, 14, true));
            var subtitle = Text(summary, 11);
            subtitle.Foreground = muted;
            labels.Children.Add(subtitle);
            row.Children.Add(labels);
            return new Border { Padding = new Thickness(9, 10, 8, 10), CornerRadius = new CornerRadius(11),
                Background = active ? Brushes.White : Brushes.Transparent, Child = row };
        }

        private void Bubble(StackPanel target, string author, string text, string time, bool own, bool image)
        {
            var card = new StackPanel();
            if (author.Length > 0)
            {
                var sender = Text(author, 12, true);
                sender.Foreground = accent;
                card.Children.Add(sender);
            }
            if (image)
            {
                var preview = new Image { Width = 65, Height = 65, Source = new BitmapImage(new Uri(Room.Asset("wozai.png"))),
                    HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 0, 0, 6) };
                card.Children.Add(preview);
            }
            var body = Text(text, 14);
            body.TextWrapping = TextWrapping.Wrap;
            card.Children.Add(body);
            if (time.Length > 0)
            {
                var stamp = Text(time, 10);
                stamp.Foreground = muted;
                stamp.Margin = new Thickness(0, 4, 0, 0);
                card.Children.Add(stamp);
            }
            target.Children.Add(new Border {
                MaxWidth = 465, HorizontalAlignment = own ? HorizontalAlignment.Right : HorizontalAlignment.Left,
                Background = own ? outgoing : neutral, Child = card, CornerRadius = new CornerRadius(13),
                Padding = new Thickness(13, 8, 13, 8), Margin = new Thickness(0, 0, 0, 8)
            });
        }

        private Button ActionButton(string label, bool primary, Action action)
        {
#if WPF_UI
            Button button = new Wpf.Ui.Controls.Button();
#else
            Button button = new Button();
#endif
            button.Content = label;
            button.MinWidth = 66;
            button.MinHeight = 39;
            button.Padding = new Thickness(12, 6, 12, 6);
            button.FontSize = 13;
            button.Margin = new Thickness(0, 0, 4, 0);
            button.Background = primary ? accent : Brushes.Transparent;
            button.Foreground = primary ? Brushes.White : ink;
            button.BorderThickness = new Thickness(0);
            button.Click += (_, __) => action();
            return button;
        }

        private TextBlock Text(string text, double size, bool bold = false)
        {
            return new TextBlock { Text = text, FontSize = size, Foreground = ink,
                FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal };
        }

        private static Brush ColorBrush(string value) => new SolidColorBrush((Color)ColorConverter.ConvertFromString(value));

#if MICA
        [StructLayout(LayoutKind.Sequential)]
        private struct Margins { public int left, right, top, bottom; }

        [DllImport("dwmapi.dll")]
        private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

        [DllImport("dwmapi.dll")]
        private static extern int DwmExtendFrameIntoClientArea(IntPtr hwnd, ref Margins margins);

        private void ApplyMica(DockPanel sidebar)
        {
            var handle = new WindowInteropHelper(this).Handle;
            int mainWindowBackdrop = 2;
            var margins = new Margins { left = -1, right = -1, top = -1, bottom = -1 };
            if (DwmSetWindowAttribute(handle, 38, ref mainWindowBackdrop, sizeof(int)) != 0 ||
                DwmExtendFrameIntoClientArea(handle, ref margins) != 0) return;
            Background = Brushes.Transparent;
            ((HwndSource)PresentationSource.FromVisual(this)).CompositionTarget.BackgroundColor = Colors.Transparent;
            sidebar.Background = new SolidColorBrush(Color.FromArgb(100, 233, 236, 248));
            Room.Observed("mica-request-accepted");
        }
#endif
    }
}
