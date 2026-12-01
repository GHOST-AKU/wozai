using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

namespace Wozai.UiLab
{
    internal sealed class Room : IDisposable
    {
        private static readonly Encoding Utf8 = new UTF8Encoding(false);
        private readonly Action<string> notify;
        private readonly string profile = Path.Combine(Path.GetTempPath(), "wozai-ui-lab-" + Guid.NewGuid().ToString("N"));
        private Process child;
        private StreamWriter input;
        private volatile bool closed;

        internal Room(Action<string> notify) { this.notify = notify; }

        internal static string Asset(string file)
        {
            return Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "assets", file);
        }

        internal static string[] Scene()
        {
            return File.ReadAllLines(Asset("scene.txt"), Utf8);
        }

        // Evidence is written only when the test runner supplies an isolated output directory.
        internal static void Observed(string line)
        {
            var directory = Environment.GetEnvironmentVariable("WOZAI_UI_PROBE_DIR");
            if (!string.IsNullOrEmpty(directory))
                File.AppendAllText(Path.Combine(directory, "observed.txt"), line + "\n", Utf8);
        }

        internal static bool ParseMessage(string line, out string author, out string body)
        {
            var fields = line.Split(new[] { "  " }, 3, StringSplitOptions.None);
            long timestamp;
            if (fields.Length == 3 && long.TryParse(fields[0], out timestamp))
            {
                author = fields[1];
                body = fields[2];
                return true;
            }
            author = body = "";
            return false;
        }

        internal void Open()
        {
            if (child != null) return;
            try
            {
                var exe = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "core", "nearbyim.exe");
                var args = "--profile \"" + profile + "\" --name \"Windows UI Lab\" nearby --bind 127.0.0.1:0 --no-discovery";
                var peer = Environment.GetEnvironmentVariable("WOZAI_UI_PEER");
                if (!string.IsNullOrEmpty(peer) && Regex.IsMatch(peer, @"\A127\.0\.0\.1:[1-9][0-9]{0,4}\z"))
                    args += " --peer " + peer;
                child = new Process
                {
                    StartInfo = new ProcessStartInfo(exe, args)
                    {
                        UseShellExecute = false, CreateNoWindow = true,
                        RedirectStandardOutput = true, RedirectStandardInput = true,
                        RedirectStandardError = true, StandardOutputEncoding = Utf8,
                        StandardErrorEncoding = Utf8
                    },
                    EnableRaisingEvents = true
                };
                child.OutputDataReceived += (s, e) => { if (!closed && e.Data != null) notify(e.Data); };
                child.ErrorDataReceived += (s, e) => { if (!closed && e.Data != null) notify(e.Data); };
                child.Exited += (s, e) => { if (!closed) notify("Core stopped"); };
                child.Start();
                input = new StreamWriter(child.StandardInput.BaseStream, Utf8) { AutoFlush = true };
                child.BeginOutputReadLine();
                child.BeginErrorReadLine();
            }
            catch (Exception ex) when (ex is IOException || ex is InvalidOperationException || ex is System.ComponentModel.Win32Exception)
            {
                notify("Core error: " + ex.Message);
            }
        }

        internal bool Send(string text)
        {
            if (input == null || text.Length == 0 || text.StartsWith("/", StringComparison.Ordinal) ||
                text.Contains("\r") || text.Contains("\n") || Utf8.GetByteCount(text) > 512) return false;
            try { input.WriteLine(text); return true; }
            catch (IOException) { return false; }
        }

        public void Dispose()
        {
            if (closed) return;
            closed = true;
            var process = child;
            var writer = input;
            if (process == null) return;
            // Keep window shutdown independent of pipe backpressure and mesh checkpointing.
            var cleanup = new Thread(() =>
            {
                try
                {
                    if (!process.HasExited)
                    {
                        try { writer?.WriteLine("/quit"); } catch (IOException) { }
                        if (!process.WaitForExit(1800)) { process.Kill(); process.WaitForExit(1800); }
                    }
                }
                catch (InvalidOperationException) { }
                finally
                {
                    writer?.Dispose();
                    process.Dispose();
                    try { if (Directory.Exists(profile)) Directory.Delete(profile, true); }
                    catch (IOException) { }
                    catch (UnauthorizedAccessException) { }
                }
            });
            cleanup.Start();
        }
    }
}
