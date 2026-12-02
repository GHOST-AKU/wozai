"""Exercise the actual Windows window and two independent Mesh processes."""
import ctypes as c
from ctypes import wintypes as w
from pathlib import Path
import re
import subprocess
import tempfile
import threading
import time
import os

from PIL import ImageGrab

user = c.WinDLL("user32", use_last_error=True)
kernel = c.WinDLL("kernel32", use_last_error=True)
dwm = c.WinDLL("dwmapi")
enum_callback = c.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
user.EnumWindows.argtypes = [enum_callback, w.LPARAM]
user.GetWindowThreadProcessId.argtypes = [w.HWND, c.POINTER(w.DWORD)]
user.IsWindowVisible.argtypes = [w.HWND]
user.GetWindowTextLengthW.argtypes = [w.HWND]
user.GetWindowRect.argtypes = [w.HWND, c.POINTER(w.RECT)]
user.GetClientRect.argtypes = [w.HWND, c.POINTER(w.RECT)]
user.ClientToScreen.argtypes = [w.HWND, c.POINTER(w.POINT)]
user.SetCursorPos.argtypes = [c.c_int, c.c_int]
user.mouse_event.argtypes = [w.DWORD, w.DWORD, w.DWORD, w.DWORD, c.c_size_t]
user.GetDlgItem.argtypes = [w.HWND, c.c_int]
user.GetDlgItem.restype = w.HWND
user.ShowWindow.argtypes = [w.HWND, c.c_int]
user.MoveWindow.argtypes = [w.HWND, c.c_int, c.c_int, c.c_int, c.c_int, w.BOOL]
user.SetForegroundWindow.argtypes = [w.HWND]
user.GetForegroundWindow.restype = w.HWND
user.PostMessageW.argtypes = [w.HWND, w.UINT, w.WPARAM, w.LPARAM]
user.keybd_event.argtypes = [w.BYTE, w.BYTE, w.DWORD, c.c_size_t]
user.OpenClipboard.argtypes = [w.HWND]
user.SetClipboardData.argtypes = [w.UINT, w.HANDLE]
user.SetClipboardData.restype = w.HANDLE
user.GetDesktopWindow.restype = w.HWND
dwm.DwmGetWindowAttribute.argtypes = [w.HWND, w.DWORD, w.LPVOID, w.DWORD]
kernel.GlobalAlloc.argtypes = [w.UINT, c.c_size_t]
kernel.GlobalAlloc.restype = w.HANDLE
kernel.GlobalLock.argtypes = [w.HANDLE]
kernel.GlobalLock.restype = w.LPVOID
kernel.GlobalUnlock.argtypes = [w.HANDLE]
kernel.GlobalFree.argtypes = [w.HANDLE]
kernel.GlobalFree.restype = w.HANDLE


def until(check, label, timeout=35):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = check()
        if result:
            return result
        time.sleep(.05)
    raise AssertionError(label)


def find_window(pid):
    hits = []

    @enum_callback
    def collect(hwnd, _):
        owned = w.DWORD()
        user.GetWindowThreadProcessId(hwnd, c.byref(owned))
        if owned.value == pid and user.IsWindowVisible(hwnd) and user.GetWindowTextLengthW(hwnd):
            hits.append(hwnd)
        return True

    user.EnumWindows(collect, 0)
    return hits[0] if hits else None


def capture(window, path, native_buttons=False):
    time.sleep(.45)
    bounds = w.RECT()
    if dwm.DwmGetWindowAttribute(window, 9, c.byref(bounds), c.sizeof(bounds)) != 0:
        if not user.GetWindowRect(window, c.byref(bounds)):
            raise c.WinError(c.get_last_error())
    with ImageGrab.grab(bbox=(bounds.left, bounds.top, bounds.right, bounds.bottom)) as image:
        image.save(path)
        with image.crop((24, 60, image.width - 24, image.height - 60)) as content:
            if not any(low != high for low, high in content.getextrema()):
                raise AssertionError("The title bar appeared before the application rendered its content")
        if native_buttons:
            for control_id in (1, 2, 3, 4):  # Chats, Nearby, Attach, Send.
                control = user.GetDlgItem(window, control_id)
                rect = w.RECT()
                if not control or not user.GetWindowRect(control, c.byref(rect)):
                    raise AssertionError(f"Native button {control_id} was not created")
                with image.crop((rect.left - bounds.left + 5, rect.top - bounds.top + 5,
                                 rect.right - bounds.left - 5, rect.bottom - bounds.top - 5)) as pixels:
                    if not any(high - low > 20 for low, high in pixels.getextrema()):
                        raise AssertionError(f"Direct2D drawing obscured native button {control_id}")


def keys(*codes):
    for code in codes:
        user.keybd_event(code, 0, 0, 0)
    for code in reversed(codes):
        user.keybd_event(code, 0, 2, 0)


def clipboard(body):
    data = (body + "\0").encode("utf-16-le")
    until(lambda: user.OpenClipboard(user.GetDesktopWindow()), "Clipboard busy", timeout=5)
    handle = None
    try:
        if not user.EmptyClipboard():
            raise c.WinError(c.get_last_error())
        handle = kernel.GlobalAlloc(2, len(data))
        if not handle:
            raise c.WinError(c.get_last_error())
        pointer = kernel.GlobalLock(handle)
        if not pointer:
            raise c.WinError(c.get_last_error())
        c.memmove(pointer, data, len(data))
        kernel.GlobalUnlock(handle)
        if not user.SetClipboardData(13, handle):
            raise c.WinError(c.get_last_error())
        handle = None  # Ownership transfers to the clipboard.
    finally:
        if handle:
            kernel.GlobalFree(handle)
        user.CloseClipboard()


def stop(process, window=None):
    if process.poll() is None:
        try:
            if window:
                user.PostMessageW(window, 0x10, 0, 0)
            elif process.stdin:
                process.stdin.write("/quit\n")
                process.stdin.flush()
            process.wait(timeout=8)
        except (OSError, subprocess.TimeoutExpired):
            process.kill()
            process.wait()


def run(exe, output, native_buttons=False, chat_preview=False, peer_exe=None):
    output.mkdir(parents=True, exist_ok=True)
    for name in ("observed.txt", "chat.png", "chat-dark.png", "compact.png", "nearby.png", "failure.png"):
        (output / name).unlink(missing_ok=True)
    user.SetProcessDPIAware()
    outbound, inbound = "同一界面场景 · 发出", "回环节点 · 收到"
    with tempfile.TemporaryDirectory(prefix="wozai-ui-lab-peer-") as profile, \
            (output / "peer.log").open("wb") as log, \
            (output / "window.log").open("wb") as app_log:
        peer = subprocess.Popen(
            [str(peer_exe or (exe.parent / "core" / "nearbyim.exe")), "--profile", profile,
             "--name", "Loopback peer", "nearby", "--bind", "127.0.0.1:0", "--no-discovery"],
            text=True, encoding="utf-8", stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW)
        lines = []

        def read_peer():
            for line in peer.stdout:
                lines.append(line.rstrip())
                log.write(line.encode("utf-8"))
                log.flush()

        reader = threading.Thread(target=read_peer, daemon=True)
        reader.start()

        def address():
            return next((match[0] for line in lines
                         if (match := re.search(r"127\.0\.0\.1:\d+", line))), None)

        app = window = None
        started = time.perf_counter()
        try:
            endpoint = until(address, "Loopback Mesh peer did not start")
            env = {**os.environ, "WOZAI_UI_PEER": endpoint, "WOZAI_UI_PROBE_DIR": str(output)}
            system = Path(os.environ["SystemRoot"])
            env["PATH"] = os.pathsep.join(str(directory) for directory in (system / "System32", system))
            for name in ("DOTNET_ROOT", "QT_PLUGIN_PATH", "QML_IMPORT_PATH", "QML2_IMPORT_PATH"):
                env.pop(name, None)
            started = time.perf_counter()
            app = subprocess.Popen([str(exe)], cwd=exe.parent, env=env, stdout=app_log, stderr=app_log)
            def window_or_exit():
                if app.poll() is not None:
                    raise AssertionError(f"App exited with {app.returncode:#x} before showing its window")
                return find_window(app.pid)
            window = until(window_or_exit, "Windows did not create a visible application window")
            startup_ms = round((time.perf_counter() - started) * 1000)
            user.ShowWindow(window, 9)
            user.MoveWindow(window, 16, 16, min(1080, user.GetSystemMetrics(0) - 32),
                            min(720, user.GetSystemMetrics(1) - 48), True)
            until(lambda: user.SetForegroundWindow(window) or user.GetForegroundWindow() == window,
                  "Could not focus application window", timeout=8)

            def observations():
                path = output / "observed.txt"
                return path.read_text("utf-8").splitlines() if path.exists() else []

            if chat_preview:
                until(lambda: "chat-ready|1287" in observations(), "Long history did not load")
            capture(window, output / "chat.png", native_buttons)

            extra = exercise_chat(window, output, observations) if chat_preview else {}
            keys(0x11, 0x32)  # Ctrl+2 brings up Nearby and focuses the composer.
            until(lambda: "ready" in observations(), "Nearby did not open a real loopback listener")
            clipboard(outbound)
            keys(0x11, 0x56)
            time.sleep(.2)
            keys(0x0d)
            until(lambda: any(line.endswith("  Windows UI Lab  " + outbound) for line in lines),
                  "Peer did not receive the exact Unicode text and UI sender nickname")
            peer.stdin.write(inbound + "\n")
            peer.stdin.flush()
            until(lambda: "received|" + inbound in observations(),
                  "Application did not render the returning text")
            capture(window, output / "nearby.png", native_buttons)
            return {"status": "passed", "visible_window_ms": startup_ms,
                    "outbound_text_and_sender": True, "incoming_text_in_window": True,
                    "mica_request_accepted": "mica-request-accepted" in observations(), **extra}
        except Exception:
            if window and app.poll() is None:
                try:
                    capture(window, output / "failure.png")
                except (AssertionError, OSError, ValueError):
                    pass
            raise
        finally:
            if app:
                stop(app, window)
            stop(peer)
            reader.join(timeout=5)


def exercise_chat(window, output, observations):
    rect = w.RECT()
    if not user.GetClientRect(window, c.byref(rect)):
        raise c.WinError(c.get_last_error())
    position = w.POINT(rect.right * 2 // 3, rect.bottom // 2)
    if not user.ClientToScreen(window, c.byref(position)):
        raise c.WinError(c.get_last_error())
    user.SetCursorPos(position.x, position.y)
    previous_checks = observations().count("history-scrolled")
    started = time.perf_counter()
    user.mouse_event(0x0800, 0, 0, 360, 0)
    until(lambda: observations().count("history-scrolled") > previous_checks,
          "Mouse wheel did not scroll the long history")
    observed_scroll_ms = round((time.perf_counter() - started) * 1000)

    keys(0x11, 0x44)  # Ctrl+D switches theme.
    until(lambda: "theme-dark" in observations(), "Dark theme shortcut did not take effect")
    capture(window, output / "chat-dark.png")
    user.MoveWindow(window, 16, 16, 640, min(660, user.GetSystemMetrics(1) - 48), True)
    until(lambda: "sidebar-compact" in observations(), "Narrow window did not switch sidebar layout")
    capture(window, output / "compact.png")
    return {"history_rows": 1287, "wheel_scroll_observed": True,
            "wheel_observed_ms_poll_50ms": observed_scroll_ms,
            "dark_theme": True, "compact_layout": True}
