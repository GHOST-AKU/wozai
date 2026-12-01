using System.Diagnostics;
using System.Net;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using WoZai.Next.Services;

namespace WoZai.Next.Mesh;

internal sealed class MeshClient : IAsyncDisposable
{
    private readonly string? _profile;
    private readonly Action<Action> _dispatch;
    private readonly SemaphoreSlim _commands = new(1, 1), _events = new(128, 128), _lifecycle = new(1, 1);
    private Process? _core;
    private Microsoft.Win32.SafeHandles.SafeFileHandle? _job;
    private BluetoothMesh? _radio;
    private CancellationTokenSource? _stop;
    private Task? _reader, _stderr;
    private TaskCompletionSource<int>? _ready;
    private long _generation;
    private bool _cleanupIncomplete;
    private readonly HashSet<string> _neighbors = new();
    private readonly List<MeshMessage> _messages = new();
    private readonly Dictionary<string, PendingSend> _requests = new();
    public IReadOnlyList<MeshMessage> Messages => _messages;
    public int Neighbors => _neighbors.Count;
    public bool Running { get; private set; }
    public bool Starting { get; private set; }
    public bool BluetoothAvailable { get; private set; }
    public string Error { get; private set; } = "";
    public event Action? Changed;
    public MeshClient(Action<Action> dispatch, string? profile = null) { _dispatch = dispatch; _profile = profile; }

    private string PrivateState()
    {
        var root = Path.Combine(_profile ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "WoZaiNext"), "Mesh");
        var sid = WindowsIdentity.GetCurrent().User ?? throw new IOException("identity_unavailable");
        var info = new DirectoryInfo(root);
        if (info.Exists)
        {
            if ((info.Attributes & FileAttributes.ReparsePoint) != 0) throw new IOException("state_redirect");
            var access = info.GetAccessControl();
            if (!access.AreAccessRulesProtected || !sid.Equals(access.GetOwner(typeof(SecurityIdentifier)))) throw new IOException("state_not_private");
            foreach (FileSystemAccessRule rule in access.GetAccessRules(true, true, typeof(SecurityIdentifier)))
                if (rule.AccessControlType == AccessControlType.Allow && !rule.IdentityReference.Equals(sid)) throw new IOException("state_not_private");
        }
        else
        {
            Directory.CreateDirectory(root);
            var access = new DirectorySecurity(); access.SetOwner(sid); access.SetAccessRuleProtection(true, false);
            access.AddAccessRule(new FileSystemAccessRule(sid, FileSystemRights.FullControl,
                InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
            new DirectoryInfo(root).SetAccessControl(access);
        }
        return root;
    }
    public async Task StartAsync()
    {
        await _lifecycle.WaitAsync();
        var stage="meshCoreStopped";
        try
        {
            if (_cleanupIncomplete) { Error="meshCleanupIncomplete"; Changed?.Invoke(); return; }
            if (Running || Starting) return;
            await CleanupAsync();
            var token = ++_generation;
            Starting = true; Error = ""; Changed?.Invoke();
            _stop = new CancellationTokenSource();
            _ready = new(TaskCreationOptions.RunContinuationsAsynchronously);
            var start = new ProcessStartInfo(Path.Combine(AppContext.BaseDirectory, "kernel", "mesh-lab.exe")) {
                UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true,
                RedirectStandardOutput = true, RedirectStandardError = true,
                StandardInputEncoding = new UTF8Encoding(false, true), StandardOutputEncoding = new UTF8Encoding(false, true)
            };
            start.ArgumentList.Add("run"); start.ArgumentList.Add("--state"); start.ArgumentList.Add(PrivateState());
            start.ArgumentList.Add("--listen"); start.ArgumentList.Add("0.0.0.0:0");
            start.ArgumentList.Add("--discover"); start.ArgumentList.Add("--relay");
            _core = Process.Start(start) ?? throw new IOException("core_start_failed");
            _job = CoreJob.Attach(_core);
            _reader = ReadAsync(_core.StandardOutput, token, _stop.Token);
            _stderr = DrainAsync(_core.StandardError, _stop.Token);
            int port = await _ready.Task.WaitAsync(TimeSpan.FromSeconds(10), _stop.Token);
            Running = true; Starting = false; Changed?.Invoke();
            _radio = new BluetoothMesh(port, _dispatch, key => { _cleanupIncomplete=true; Error = key; Changed?.Invoke(); });
            try {
                await _radio.StartAsync().WaitAsync(TimeSpan.FromSeconds(20), _stop.Token);
                BluetoothAvailable = true;
            } catch (Exception) {
                try { await _radio.DisposeAsync(); } catch { _cleanupIncomplete = true; }
                _radio = null;
            }
            Changed?.Invoke();
        }
        catch (Exception) { await CleanupAsync(); Starting = false; Error = _cleanupIncomplete ? "meshCleanupIncomplete" : stage; Changed?.Invoke(); }
        finally { _lifecycle.Release(); }
    }
    private async Task ReadAsync(StreamReader reader, long generation, CancellationToken stop)
    {
        var ready = _ready;
        try
        {
            var buffer = new char[512]; var line = new StringBuilder();
            while (true)
            {
                int count = await reader.ReadAsync(buffer.AsMemory(), stop).ConfigureAwait(false);
                if (count == 0) break;
                for (int i = 0; i < count; i++)
                {
                    if (buffer[i] != '\n') { if (line.Length >= 16384) throw new IOException("event_bound"); line.Append(buffer[i]); continue; }
                    using var json = JsonDocument.Parse(line.ToString(), new JsonDocumentOptions { MaxDepth = 32 }); line.Clear();
                    var value = json.RootElement.Clone();
                    if (value.GetProperty("event").GetString() == "ready")
                    {
                        var endpoint = IPEndPoint.Parse(value.GetProperty("address").GetString()!);
                        if (!IPAddress.Any.Equals(endpoint.Address)) throw new IOException("core_endpoint");
                        ready?.TrySetResult(endpoint.Port);
                    }
                    await _events.WaitAsync(stop).ConfigureAwait(false);
                    _dispatch(() => { try { if (_generation == generation) Apply(value); } finally { _events.Release(); } });
                }
            }
            if (!stop.IsCancellationRequested) throw new IOException("core_ended");
        }
        catch (Exception) {
            ready?.TrySetException(new IOException("core_failed"));
            if (!stop.IsCancellationRequested) _dispatch(() => { if (_generation == generation) _ = StopAsync("meshCoreStopped"); });
        }
    }
    private static async Task DrainAsync(StreamReader reader, CancellationToken stop)
    {
        var buffer = new char[512];
        try { while (await reader.ReadAsync(buffer.AsMemory(), stop).ConfigureAwait(false) != 0) { } } catch (Exception) { }
    }
    private void Apply(JsonElement value)
    {
        string kind = value.GetProperty("event").GetString()!;
        string Get(string key) => value.TryGetProperty(key, out var item) && item.ValueKind == JsonValueKind.String ? item.GetString()! : "";
        switch (kind)
        {
            case "neighbor_up": _neighbors.Add(Get("peer")); break;
            case "neighbor_down": _neighbors.Remove(Get("peer")); break;
            case "queued":
                var request = Get("request");
                if (_requests.Remove(request, out var pending)) { _messages.Add(new(Get("id"), pending.Body, pending.Nickname, true, "meshQueued", DateTimeOffset.Now)); pending.Accepted.TrySetResult(true); }
                break;
            case "message":
                var nickname = Get("nickname");
                if (nickname.Length == 0)
                {
                    var origin = value.GetProperty("path")[0].GetString() ?? "";
                    nickname = origin[..Math.Min(8, origin.Length)];
                }
                if (_messages.All(m => m.Id != Get("id")))
                    _messages.Add(new(Get("id"), Get("text"), nickname, false, "meshReceived", DateTimeOffset.Now));
                break;
            case "handed": Update(Get("id"), "meshHanded"); break;
            case "expired": Update(Get("id"), "meshExpired"); break;
            case "error":
                if (_requests.Remove(Get("request"), out var rejected)) rejected.Accepted.TrySetException(new IOException("send_unconfirmed"));
                break;
            default: return;
        }
        if (_messages.Count > 200) _messages.RemoveRange(0, _messages.Count - 200);
        Changed?.Invoke();
    }
    private void Update(string id, string state) { int index = _messages.FindIndex(m => m.Id == id); if (index >= 0) _messages[index] = _messages[index] with { State = state }; }
    private async Task CommandAsync(object command)
    {
        if (!await _commands.WaitAsync(0)) throw new IOException("command_busy");
        try
        {
            var core = _core ?? throw new IOException("core_stopped");
            await core.StandardInput.WriteLineAsync(JsonSerializer.Serialize(command)).WaitAsync(TimeSpan.FromSeconds(3));
            await core.StandardInput.FlushAsync().WaitAsync(TimeSpan.FromSeconds(3));
        }
        catch { _ = StopAsync("meshCoreStopped"); throw; }
        finally { _commands.Release(); }
    }
    public static int BodyLimit(string nickname)
    {
        var nameBytes = TextInput.Bytes(nickname);
        var valid = !string.IsNullOrWhiteSpace(nickname) && nameBytes is > 0 and <= 128 &&
            nickname.EnumerateRunes().Count() <= 32 && !nickname.Any(c =>
                char.IsControl(c) || c is '\u061c' or '\u200e' or '\u200f' or >= '\u2028' and <= '\u202e' or >= '\u2066' and <= '\u2069');
        return valid ? 2048 - "[WoZai Mesh] \n".Length - nameBytes : 2048;
    }
    public async Task SendAsync(string text, string nickname)
    {
        if (!Running || !TextInput.CanSend(text, BodyLimit(nickname)) || _requests.Count >= 4) throw new IOException("send_bound");
        var request = Guid.NewGuid().ToString("N");
        var pending = new PendingSend(text, nickname);
        _requests.Add(request, pending);
        try { await CommandAsync(new { cmd = "send", text, nickname, ttl = 60, hops = 4, request }); await pending.Accepted.Task.WaitAsync(TimeSpan.FromSeconds(5)); }
        catch { _requests.Remove(request); throw; }
    }
    public async Task StopAsync(string error = "")
    {
        _stop?.Cancel(); _radio?.RequestStop();
        await _lifecycle.WaitAsync();
        try { ++_generation; await CleanupAsync(); Error = _cleanupIncomplete ? "meshCleanupIncomplete" : error; Changed?.Invoke(); } finally { _lifecycle.Release(); }
    }
    private void FailRequests() {
        foreach (var request in _requests.Values) request.Accepted.TrySetException(new IOException("send_unconfirmed"));
        _requests.Clear();
    }
    private sealed record PendingSend(string Body, string Nickname) {
        public TaskCompletionSource<bool> Accepted { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
    }
    private async Task CleanupAsync()
    {
        ++_generation;
        _stop?.Cancel();
        if (_radio is not null) { try { await _radio.DisposeAsync(); } catch { _cleanupIncomplete=true; } finally { _radio=null; } }
        if (_core is not null)
        {
            try {
                bool entered = await _commands.WaitAsync(TimeSpan.FromSeconds(1));
                if (entered) {
                    try {
                        await _core.StandardInput.WriteLineAsync("{\"cmd\":\"quit\"}").WaitAsync(TimeSpan.FromSeconds(1));
                        await _core.StandardInput.FlushAsync().WaitAsync(TimeSpan.FromSeconds(1));
                    } finally { _commands.Release(); }
                }
                _core.StandardInput.Close(); await _core.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(3));
            }
            catch { try { _core.Kill(true); await _core.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(3)); } catch { } }
            _core.Dispose(); _core = null;
        }
        _job?.Dispose(); _job = null;
        if (_reader is not null) try { await _reader.WaitAsync(TimeSpan.FromSeconds(2)); } catch { }
        if (_stderr is not null) try { await _stderr.WaitAsync(TimeSpan.FromSeconds(2)); } catch { }
        _reader = _stderr = null; _stop?.Dispose(); _stop = null;
        _neighbors.Clear(); FailRequests(); Running = Starting = BluetoothAvailable = false;
        for (int i=0;i<_messages.Count;i++) if (_messages[i].Own && _messages[i].State == "meshQueued") _messages[i]=_messages[i] with { State="meshStopped" };
    }
    public async ValueTask DisposeAsync() { await StopAsync(); }
}
internal sealed record MeshMessage(string Id, string Body, string Nickname, bool Own, string State, DateTimeOffset Time);
