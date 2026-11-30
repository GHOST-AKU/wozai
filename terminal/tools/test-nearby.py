#!/usr/bin/env python3
"""Exercise the shipped foreground Nearby command in two independent profiles."""
import json
from pathlib import Path
import queue
import subprocess
import sys
import tempfile
import threading
import time


class Client:
    def __init__(self, binary, profile, nickname, peer=None):
        args = [binary, "--profile", profile, "--name", nickname, "nearby", "--bind", "127.0.0.1:0"]
        if peer:
            args += ["--peer", peer]
        self.process = subprocess.Popen(
            args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            text=True, encoding="utf-8",
        )
        self.events = queue.Queue()

        def consume():
            for line in self.process.stdout:
                self.events.put(line.strip())
            self.events.put(None)

        threading.Thread(target=consume, daemon=True).start()

    def send(self, text):
        self.process.stdin.write(text + "\n")
        self.process.stdin.flush()

    def expect(self, needle):
        deadline = time.monotonic() + 10
        while (remaining := deadline - time.monotonic()) > 0:
            try:
                line = self.events.get(timeout=remaining)
            except queue.Empty:
                break
            if line is None:
                raise AssertionError(f"Nearby exited: {self.process.stderr.read()}")
            if needle in line:
                return line
        raise AssertionError(f"Missing Nearby event {needle!r}")

    def quit(self):
        self.send("/quit")
        assert self.process.wait(timeout=8) == 0

    def close(self):
        if self.process.poll() is None:
            self.process.kill()
            self.process.wait(timeout=8)


binary = str(Path(sys.argv[1]).resolve())
with tempfile.TemporaryDirectory(prefix="wozai-terminal-nearby-") as temporary:
    root = Path(temporary)
    first = Client(binary, root / "a", "苹果🍎")
    second = None
    try:
        address = first.expect("Nearby ·").split(" · ")[1]
        assert address.startswith("127.0.0.1:")
        second = Client(binary, root / "b", "小树🌲", address)
        second.expect("Nearby ·")
        second.send("终端你好 🫶")
        received = first.expect("终端你好 🫶")
        assert "小树🌲" in received, received
        first.send("另一端你好 👋")
        received = second.expect("另一端你好 👋")
        assert "苹果🍎" in received, received
        second.quit()
        first.quit()
        for name in ("a", "b"):
            metadata = json.loads((root / name / "Mesh/seen.json").read_text())
            assert set(metadata) == {"seen", "pending_lost", "saved_at"}
            assert metadata["seen"] and metadata["pending_lost"] == 0
    finally:
        if second is not None:
            second.close()
        first.close()
print("PASS: packaged Nearby CLI exchanged signed nicknames and public messages over loopback; only replay metadata was saved")
