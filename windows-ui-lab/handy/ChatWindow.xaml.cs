using Microsoft.Win32;
using System;
using System.Collections.ObjectModel;
using System.IO;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Automation;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace Wozai.UiLab
{
    public partial class ChatWindow : Window
    {
        private const double CompactWidth = 760;
        private readonly Room room;
        private readonly ThreadItem[] threads;
        private readonly ObservableCollection<Message> publicMessages = new ObservableCollection<Message>();
        private ThreadItem current;
        private ScrollViewer timelineScroll;
        private string publicDraft = "";
        private bool inNearby;
        private bool roomReady;
        private bool closing;
        private bool dark;
        private bool compactList;
        private bool changingFilter;
        private bool wheelPending;
        private bool? previousCompact;

        public ChatWindow()
        {
            threads = new[]
            {
                new ThreadItem("林间", "文件也在这里。晚点我们再从附近发几条消息。", "10:27", LoadHistory()),
                new ThreadItem("安宁", "收到，晚点聊。", "昨天", Example("安宁", "收到，晚点聊。")),
                new ThreadItem("我的电脑", "明天把原图传到电脑。", "11月21日", Example("我的电脑", "明天把原图传到电脑。"))
            };
            current = threads[0];
            room = new Room(line => Dispatcher.BeginInvoke(new Action(() => CoreLine(line))));
            InitializeComponent();
            AutomationProperties.SetAutomationId(Nearby, "Nearby");
            Threads.ItemsSource = threads;
            Threads.SelectedItem = current;
            SetPage(false, false);
            Closed += (_, __) => { closing = true; room.Dispose(); };
        }

        private static ObservableCollection<Message> LoadHistory()
        {
            var result = new ObservableCollection<Message>();
            foreach (var line in File.ReadLines(Room.Asset("history.tsv")))
            {
                var parts = line.Split(new[] { '\t' }, 3);
                if (parts.Length != 3) continue;
                var (kind, time, body) = (parts[0], parts[1], parts[2]);
                if (kind == "image" || kind == "file")
                {
                    var path = Room.Asset(kind == "image" ? "wozai.png" : body);
                    result.Add(Message.Attachment(path, body, time, kind == "image", "林间"));
                }
                else
                {
                    result.Add(new Message(kind, time, body));
                }
            }
            return result;
        }

        private static ObservableCollection<Message> Example(string author, string text)
        {
            return new ObservableCollection<Message>
            {
                new Message("date", "", "较早"),
                new Message("incoming", "10:12", text, author)
            };
        }

        private void WindowLoaded(object sender, RoutedEventArgs e)
        {
            timelineScroll = FindScroll(Timeline);
            LayoutSidebar();
            ShowLatest();
            if (!string.IsNullOrEmpty(Environment.GetEnvironmentVariable("WOZAI_UI_PROBE_DIR")))
            {
                Dispatcher.BeginInvoke(DispatcherPriority.ApplicationIdle, new Action(() =>
                    Room.Observed("chat-ready|" + current.Messages.Count)));
            }
        }

        private static ScrollViewer FindScroll(DependencyObject element)
        {
            if (element is ScrollViewer scroll) return scroll;
            for (var index = 0; index < VisualTreeHelper.GetChildrenCount(element); index++)
            {
                var result = FindScroll(VisualTreeHelper.GetChild(element, index));
                if (result != null) return result;
            }
            return null;
        }

        private void SetPage(bool nearby, bool focus = true)
        {
            if (inNearby != nearby)
            {
                if (inNearby) publicDraft = Composer.Text;
                else current.Draft = Composer.Text;
                Composer.Text = nearby ? publicDraft : current.Draft;
            }
            inNearby = nearby;
            compactList = false;
            Timeline.ItemsSource = nearby ? publicMessages : current.Messages;
            ThreadTitle.Text = nearby ? "附近" : current.Name;
            ThreadStatus.Text = nearby ? NearbyStatus() : "本机聊天样例";
            Chats.SetResourceReference(BackgroundProperty, nearby ? "LabCanvas" : "LabAccentSoft");
            Nearby.SetResourceReference(BackgroundProperty, nearby ? "LabAccentSoft" : "LabCanvas");
            Attach.Visibility = nearby ? Visibility.Collapsed : Visibility.Visible;
            LayoutSidebar();
            ShowLatest();
            if (nearby) room.Open();
            if (focus) Composer.Focus();
        }

        private string NearbyStatus() => roomReady ? "本机回环 · 公开消息" : "正在启动本机回环…";

        private void CoreLine(string line)
        {
            if (closing) return;
            if (line.StartsWith("Nearby · ", StringComparison.Ordinal))
            {
                roomReady = true;
                if (inNearby) ThreadStatus.Text = NearbyStatus();
                Room.Observed("ready");
            }
            else if (Room.ParseMessage(line, out var author, out var body))
            {
                Append(publicMessages, new Message("incoming", TimeNow(), body, author), false, 200);
                Room.Observed("received|" + body);
            }
            else if (line.StartsWith("Core", StringComparison.Ordinal))
            {
                roomReady = false;
                if (inNearby) ThreadStatus.Text = "附近已停止";
            }
        }

        private void Send()
        {
            var text = Composer.Text.Trim();
            if (text.Length == 0) return;
            if (inNearby && (!roomReady || !room.Send(text)))
            {
                ThreadStatus.Text = "消息未排队 · 输入内容已保留";
                return;
            }
            Append(inNearby ? publicMessages : current.Messages, new Message("outgoing", TimeNow(), text),
                true, inNearby ? 200 : int.MaxValue);
            Composer.Clear();
            Composer.Focus();
        }

        private void Append(ObservableCollection<Message> target, Message message, bool follow, int limit = int.MaxValue)
        {
            var visible = ReferenceEquals(target, Timeline.ItemsSource);
            var atEnd = timelineScroll == null || timelineScroll.ScrollableHeight - timelineScroll.VerticalOffset < 36;
            if (target.Count == limit) target.RemoveAt(0);
            target.Add(message);
            if (visible && (follow || atEnd)) ShowLatest();
            else if (visible) Latest.Visibility = Visibility.Visible;
        }

        private void ShowLatest()
        {
            Latest.Visibility = Visibility.Collapsed;
            if (Timeline.Items.Count == 0) return;
            Timeline.ScrollIntoView(Timeline.Items[Timeline.Items.Count - 1]);
            timelineScroll?.ScrollToEnd();
        }

        private void TimelineScrolled(object sender, ScrollChangedEventArgs e)
        {
            if (timelineScroll == null || e.VerticalChange == 0) return;
            var old = timelineScroll.ScrollableHeight - e.VerticalOffset;
            if (old < 36) Latest.Visibility = Visibility.Collapsed;
            if (old > 38 && e.VerticalChange < 0)
            {
                Latest.Visibility = Visibility.Visible;
                if (!inNearby && wheelPending)
                {
                    wheelPending = false;
                    Room.Observed("history-scrolled");
                }
            }
        }

        private void TimelineWheel(object sender, MouseWheelEventArgs e) => wheelPending = e.Delta > 0;

        private void FilterThreads(object sender, TextChangedEventArgs e)
        {
            if (Threads == null) return;
            var query = Search.Text.Trim();
            changingFilter = true;
            Threads.ItemsSource = threads.Where(t => t.Name.IndexOf(query, StringComparison.CurrentCultureIgnoreCase) >= 0 ||
                t.Summary.IndexOf(query, StringComparison.CurrentCultureIgnoreCase) >= 0).ToArray();
            Threads.SelectedItem = current;
            changingFilter = false;
        }

        private void SelectThread(object sender, SelectionChangedEventArgs e)
        {
            if (changingFilter || Timeline == null || !(Threads.SelectedItem is ThreadItem thread)) return;
            if (inNearby)
            {
                publicDraft = Composer.Text;
                inNearby = false;
            }
            else current.Draft = Composer.Text;
            current = thread;
            Composer.Text = current.Draft;
            SetPage(false);
        }

        private void AttachFile(object sender, RoutedEventArgs e)
        {
            if (inNearby) return;
            var dialog = new OpenFileDialog { Title = "选择图片或文件", CheckFileExists = true };
            if (dialog.ShowDialog(this) != true) return;
            var path = dialog.FileName;
            var image = new[] { ".png", ".jpg", ".jpeg", ".bmp", ".gif" }
                .Contains(Path.GetExtension(path), StringComparer.OrdinalIgnoreCase);
            Append(current.Messages, Message.Attachment(path, Path.GetFileName(path), TimeNow(), image, "我"), true);
        }

        private void OpenAttachment(object sender, RoutedEventArgs e)
        {
            var item = (Message)((Button)sender).Tag;
            if (item.Kind == "image" && item.Preview != null)
            {
                new HandyControl.Controls.ImageBrowser(item.Path) { Owner = this }.ShowDialog();
            }
            else
            {
                MessageBox.Show(this, item.Body + "\n\n" + item.Path, "本机文件", MessageBoxButton.OK);
            }
        }

        private void WindowKeys(object sender, KeyEventArgs e)
        {
            if (Keyboard.Modifiers != ModifierKeys.Control) return;
            switch (e.Key)
            {
                case Key.D1: SetPage(false); break;
                case Key.D2: SetPage(true); break;
                case Key.D: ChangeTheme(sender, e); break;
                case Key.F: compactList = true; LayoutSidebar(); Search.Focus(); break;
                default: return;
            }
            e.Handled = true;
        }

        private void LayoutSidebar()
        {
            if (Sidebar == null || CompactThreads == null) return;
            var compact = ActualWidth > 0 && ActualWidth < CompactWidth;
            if (compact != previousCompact)
            {
                previousCompact = compact;
                Room.Observed(compact ? "sidebar-compact" : "sidebar-wide");
            }
            var show = !inNearby && (!compact || compactList);
            SidebarColumn.Width = new GridLength(show ? (compact ? 220 : 280) : 0);
            Sidebar.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
            CompactThreads.Visibility = compact && !inNearby ? Visibility.Visible : Visibility.Collapsed;
        }

        private void ChangeTheme(object sender, RoutedEventArgs e)
        {
            dark = !dark;
            ChatApp.SetTheme(dark);
            Theme.Content = dark ? "浅色" : "深色";
            Room.Observed(dark ? "theme-dark" : "theme-light");
        }

        private void ComposerKeys(object sender, KeyEventArgs e)
        {
            if (e.Key != Key.Enter) return;
            e.Handled = true;
            Send();
        }

        private void ShowChats(object sender, RoutedEventArgs e) => SetPage(false);
        private void ShowNearby(object sender, RoutedEventArgs e) => SetPage(true);
        private void SendClicked(object sender, RoutedEventArgs e) => Send();
        private void GoLatest(object sender, RoutedEventArgs e) => ShowLatest();
        private void ToggleThreads(object sender, RoutedEventArgs e) { compactList = !compactList; LayoutSidebar(); }
        private void WindowSizeChanged(object sender, SizeChangedEventArgs e) => LayoutSidebar();
        private static string TimeNow() => DateTime.Now.ToString("HH:mm");

        public sealed class ThreadItem
        {
            public string Name { get; }
            public string Summary { get; }
            public string Date { get; }
            public string Initial => Name.Substring(0, 1);
            internal string Draft { get; set; } = "";
            internal ObservableCollection<Message> Messages { get; }

            internal ThreadItem(string name, string summary, string date, ObservableCollection<Message> messages)
            {
                Name = name;
                Summary = summary;
                Date = date;
                Messages = messages;
            }
        }

        public sealed class Message
        {
            public string Kind { get; }
            public string Time { get; }
            public string Body { get; }
            public string Author { get; }
            public bool Own => Kind == "outgoing" || Author == "我";
            public string Detail => Kind == "image" ? "打开图片" : "本机文件";
            public BitmapImage Preview { get; private set; }
            internal string Path { get; private set; }

            internal Message(string kind, string time, string body, string author = "")
            {
                Kind = kind;
                Time = time;
                Body = body;
                Author = author;
            }

            internal static Message Attachment(string path, string body, string time, bool image, string author)
            {
                var message = new Message(image ? "image" : "file", time, body, author) { Path = path };
                if (!image) return message;
                try
                {
                    var bitmap = new BitmapImage();
                    bitmap.BeginInit();
                    bitmap.UriSource = new Uri(path);
                    bitmap.DecodePixelWidth = 360;
                    bitmap.CacheOption = BitmapCacheOption.OnLoad;
                    bitmap.EndInit();
                    bitmap.Freeze();
                    message.Preview = bitmap;
                    return message;
                }
                catch (Exception exception) when (exception is IOException || exception is NotSupportedException)
                {
                    return new Message("file", time, body, author) { Path = path };
                }
            }
        }
    }
}
