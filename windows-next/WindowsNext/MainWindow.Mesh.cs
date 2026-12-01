using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Windows.System;
using WoZai.Next.Mesh;
using WoZai.Next.Services;

namespace WoZai.Next;

public sealed partial class MainWindow
{
    private MeshClient? _mesh;
    private StackPanel? _meshMessages;
    private ScrollViewer? _meshScroll;
    private TextBlock? _meshStatus;
    private TextBox? _meshInput;
    private Button? _meshSend, _meshPresence;
    private MeshMessage[] _renderedMesh = [];
    private string _meshDraft = "";
    private bool _meshSending;
    private void InitializeMesh()
    {
        _mesh = new MeshClient(action => { if (!DispatcherQueue.TryEnqueue(() => action())) action(); }, _startupProfile);
        _mesh.Changed += () => { if (!_closed) UpdateMesh(); };
    }
    private void RenderMesh()
    {
        var pane = new Grid { Margin = new Thickness(30,20,30,30), MaxWidth = 930 };
        pane.RowDefinitions.Add(new() { Height = GridLength.Auto });
        pane.RowDefinitions.Add(new() { Height = new GridLength(1,GridUnitType.Star) });
        pane.RowDefinitions.Add(new() { Height = GridLength.Auto });
        var body = Stack(16); pane.Children.Add(body);
        body.Children.Add(Heading(T("nearby")));
        _renderedMesh = [];
        body.Children.Add(Text(T("meshPublic"), 13, true));
        _meshStatus = Text("", 14); body.Children.Add(_meshStatus);
        _meshMessages = Stack(12);
        _meshScroll = new ScrollViewer { Content = _meshMessages, Margin = new Thickness(0,16,0,16), VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        Grid.SetRow(_meshScroll,1); pane.Children.Add(_meshScroll);
        var footer = Stack(8); Grid.SetRow(footer,2); pane.Children.Add(footer);
        _meshInput = new TextBox { Text = _meshDraft, PlaceholderText = T("meshInput"), AcceptsReturn = true, MaxLength = 4096, MinHeight = 72, MaxHeight = 160, TextWrapping = TextWrapping.Wrap };
        AutomationProperties.SetAutomationId(_meshInput, "MeshInput");
        _meshInput.TextChanged += (_, _) => { _meshDraft = _meshInput.Text; UpdateMeshControls(); };
        _meshInput.KeyDown += (_, e) => {
            if (e.Key == VirtualKey.Enter &&
                (Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Shift) & Windows.UI.Core.CoreVirtualKeyStates.Down) == 0) {
                e.Handled = true;
                if (_meshSend?.IsEnabled == true) Run(SendMeshAsync);
            }
        };
        footer.Children.Add(_meshInput);
        var actions = Row();
        var input = _meshInput;
        actions.Children.Add(Button(T("emoji"), () => ShowEmoji(input), id: "MeshEmoji"));
        _meshSend = Button(T("send"), () => Run(SendMeshAsync), id: "MeshSend");
        actions.Children.Add(_meshSend);
        footer.Children.Add(actions);
        AutomationProperties.SetAutomationId(pane, "MeshPage"); _page.Children.Add(pane);
        UpdateMesh();
    }
    private async Task SendMeshAsync()
    {
        if (_mesh is null || _meshSending) return;
        var text = _meshDraft; _meshSending = true; UpdateMeshControls();
        try {
            await _mesh.SendAsync(text, _state.Nickname);
            if (_meshDraft == text) { _meshDraft = ""; if (_meshInput is not null) _meshInput.Text = ""; }
        } catch { ShowNotice(T("meshSendFailed")); } finally { _meshSending = false; UpdateMeshControls(); }
    }
    private void UpdateMeshControls()
    {
        if (_tab != "mesh" || _mesh is null) return;
        if (_meshSend is not null) _meshSend.IsEnabled = _mesh.Running && !_meshSending && TextInput.CanSend(_meshDraft, MeshClient.BodyLimit(_state.Nickname));
    }
    private void UpdateMesh()
    {
        if (_meshPresence is not null)
        {
            _meshPresence.Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6,
                Children = { new FontIcon { Glyph = "\uE701", FontSize = 16 }, Text(_mesh?.Neighbors.ToString() ?? "0", 13) } };
        }
        if (_tab != "mesh" || _mesh is null || _meshStatus is null || _meshMessages is null) return;
        _meshStatus.Text = (_mesh.Error.Length > 0 ? T(_mesh.Error) : T(_mesh.Starting ? "meshStarting" : _mesh.Running ? "meshLooking" : "meshOff"))
            + " · " + T("meshNeighbors") + " " + _mesh.Neighbors
            + (_mesh.Running ? " · " + T("lan") + (_mesh.BluetoothAvailable ? " + " + T("bluetooth") : "") : "");
        UpdateMeshControls();
        if (_meshMessages.Children.Count > 0 && _renderedMesh.SequenceEqual(_mesh.Messages)) return;
        _renderedMesh = _mesh.Messages.ToArray();
        bool follow = _meshScroll is null || _meshScroll.ScrollableHeight - _meshScroll.VerticalOffset < 32;
        _meshMessages.Children.Clear();
        DateTime? day = null;
        foreach (var message in _renderedMesh) {
            if (day != message.Time.Date)
            {
                day = message.Time.Date;
                _meshMessages.Children.Add(DateHeading(day.Value));
            }
            var content = Stack(5);
            content.Children.Add(Text((message.Own ? T("meshMe") : message.Nickname) + " · " + message.Time.ToString("t"), 12, true));
            var text = Text(message.Body,15); text.IsTextSelectionEnabledCompat(); content.Children.Add(text);
            if (message.Own) content.Children.Add(Text(T(message.State), 12, true));
            var bubble = Card(content);
            bubble.HorizontalAlignment = message.Own ? HorizontalAlignment.Right : HorizontalAlignment.Left;
            _meshMessages.Children.Add(bubble);
        }
        if (_renderedMesh.Length == 0) _meshMessages.Children.Add(Text(T("meshEmpty"),14,true));
        if (follow && _meshScroll is { } viewport) DispatcherQueue.TryEnqueue(() => {
            if (!ReferenceEquals(_meshScroll, viewport) || _tab != "mesh") return;
            viewport.UpdateLayout();
            viewport.ChangeView(null, viewport.ScrollableHeight, null, true);
        });
    }
}
