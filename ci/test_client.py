"""A minimal Minecraft client for ci/boot_test.py: joins an offline-mode server on localhost as a
real player and records what the server sends it.

Standard library only. Packet ids and the protocol number come from the vanilla server jar of the
same version (its data generator writes them), so no table has to be maintained per version.
"""
from __future__ import annotations

import hashlib
import json
import shutil
import socket
import struct
import subprocess
import threading
import time
import uuid
import zipfile
import zlib
from pathlib import Path


def protocol(server_jar: Path, java: str, workdir: Path) -> dict:
    """``{"version": n, "packets": {state: {direction: {name: id}}}}`` for a vanilla server jar."""
    if workdir.exists():
        shutil.rmtree(workdir)
    workdir.mkdir(parents=True)
    subprocess.run([java, "-DbundlerMainClass=net.minecraft.data.Main", "-jar", str(server_jar.resolve()), "--reports"],
                   cwd=workdir, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=300)
    report = json.loads((workdir / "generated/reports/packets.json").read_text(encoding="utf-8"))
    packets = {state: {side: {name.removeprefix("minecraft:"): p["protocol_id"] for name, p in names.items()}
                       for side, names in sides.items()} for state, sides in report.items()}
    with zipfile.ZipFile(server_jar) as jar:
        return {"version": json.loads(jar.read("version.json"))["protocol_version"], "packets": packets}


def varint(n: int) -> bytes:
    n &= 0xFFFFFFFF
    out = bytearray()
    while True:
        out.append(n & 0x7F | (0x80 if n > 0x7F else 0))
        n >>= 7
        if not n:
            return bytes(out)


def string(s: str) -> bytes:
    b = s.encode()
    return varint(len(b)) + b


def readVarint(data: bytes, at: int = 0):
    value = shift = 0
    while True:
        b = data[at]
        at += 1
        value |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80:
            return value - (1 << 32) if value >= 1 << 31 else value, at


class Client:
    """One connected player. ``packets`` holds every play packet as ``(name, payload)``, in order."""

    def __init__(self, port: int, spec: dict, name: str = "FafTester"):
        self.spec, self.name = spec, name
        self.state = "login"
        self.threshold = -1
        self.laterThreshold = None
        self.packets: list = []
        self.health = self.food = self.saturation = None
        self.error = None
        self.joined = threading.Event()
        self.writeLock = threading.Lock()
        self.sequence = 0
        self.socket = socket.create_connection(("127.0.0.1", port), timeout=60)
        self.stream = self.socket.makefile("rb")
        self._raw(varint(0) + varint(spec["version"]) + string("127.0.0.1") + struct.pack(">H", port) + varint(2))
        offline = uuid.UUID(bytes=hashlib.md5(f"OfflinePlayer:{name}".encode()).digest(), version=3)
        self.send("hello", string(name) + offline.bytes)
        threading.Thread(target=self._pump, daemon=True).start()

    # --- protocol -----------------------------------------------------------------------------

    def _raw(self, body: bytes) -> None:
        if self.threshold >= 0:
            body = varint(len(body)) + zlib.compress(body) if len(body) >= self.threshold else b"\0" + body
        with self.writeLock:
            self.socket.sendall(varint(len(body)) + body)

    def send(self, name: str, payload: bytes = b"", state: str = None) -> None:
        self._raw(varint(self.spec["packets"][state or self.state]["serverbound"][name]) + payload)

    def _frame(self) -> bytes:
        size = shift = 0
        while True:
            b = self.stream.read(1)
            if not b:
                raise EOFError("the server closed the connection")
            size |= (b[0] & 0x7F) << shift
            shift += 7
            if not b[0] & 0x80:
                break
        data = self.stream.read(size)
        if self.threshold >= 0:
            length, at = readVarint(data)
            data = zlib.decompress(data[at:]) if length else data[at:]
        return data

    def _pump(self) -> None:
        names = {state: {i: n for n, i in sides.get("clientbound", {}).items()} for state, sides in self.spec["packets"].items()}
        try:
            while True:
                data = self._frame()
                number, at = readVarint(data)
                self._handle(names[self.state].get(number, f"?{number}"), data[at:])
        except Exception as e:   # reported by the test: every wait fails with it
            self.error = self.error or repr(e)

    def _handle(self, name: str, p: bytes) -> None:
        if name in ("login_disconnect", "disconnect"):
            self.error = f"disconnected: {p[:300]!r}"
        elif name == "keep_alive":
            self.send("keep_alive", p)
        elif name == "ping":
            self.send("pong", p)
        elif self.state == "login":
            if name == "login_compression":
                self.threshold = readVarint(p)[0]
            elif name == "setup_compression":   # 26.4+: takes effect once the login is acknowledged
                self.laterThreshold = readVarint(p)[0]
            elif name in ("login_finished", "game_profile"):   # game_profile: up to 1.21.1
                self.send("login_acknowledged")
                if self.laterThreshold is not None:
                    self.threshold = self.laterThreshold
                self.state = "configuration"
                particles = varint(0) if self.spec["version"] >= 768 else b""   # since 1.21.2
                self.send("client_information", string("en_us") + b"\x04" + varint(0) + b"\x01\x7f" + varint(1) + b"\x00\x01" + particles)
        elif self.state == "configuration":
            if name == "select_known_packs":
                self.send("select_known_packs", p)
            elif name == "finish_configuration":
                self.send("finish_configuration")
                self.state = "play"
        else:
            if name == "player_position":
                # Up to 1.21.1 the teleport id comes last: after x, y, z, yaw, pitch and a flags byte.
                number, at = readVarint(p, 0 if self.spec["version"] >= 768 else 33)
                # Since 26.3 the answer repeats the position and rotation (skipping the movement between them).
                where = p[at:at + 24] + p[at + 48:at + 56] if self.spec["version"] >= 777 else b""
                self.send("accept_teleportation", varint(number) + where)
                if not self.joined.is_set():
                    if "player_loaded" in self.spec["packets"]["play"]["serverbound"]:   # since 1.21.4
                        self.send("player_loaded")
                    self.joined.set()
            elif name == "chunk_batch_finished":
                self.send("chunk_batch_received", struct.pack(">f", 20.0))
            elif name == "set_health":
                self.health = struct.unpack(">f", p[:4])[0]
                self.food, at = readVarint(p, 4)
                self.saturation = struct.unpack(">f", p[at:at + 4])[0]
            self.packets.append((name, p))

    # --- the player -----------------------------------------------------------------------------

    def command(self, command: str) -> None:
        self.send("chat_command", string(command))

    def suggestions(self, text: str):
        mark = self.mark()
        self.send("command_suggestion", varint(7) + string(text))
        return self.waitFor("command_suggestions", b"", mark=mark)

    def useItem(self) -> None:
        self.sequence += 1
        self.send("use_item", varint(0) + varint(self.sequence) + struct.pack(">ff", 0.0, 0.0))

    def openBlock(self, x: int, y: int, z: int):
        """Right-clicks a block; the id of the window it opens, or None."""
        mark = self.mark()
        self.sequence += 1
        position = (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF
        border = b"\0" if self.spec["version"] >= 768 else b""   # since 1.21.2
        self.send("use_item_on", varint(0) + struct.pack(">Q", position) + varint(1) + struct.pack(">fff", 0.5, 1.0, 0.5) + b"\0" + border + varint(self.sequence))
        opened = self.waitFor("open_screen", mark=mark, timeout=5)
        return None if opened is None else readVarint(opened)[0]

    def shiftClick(self, window: int, slot: int) -> None:
        """Without saying what it expects to happen, so the server sends the outcome."""
        self.send("container_click", varint(window) + varint(0) + struct.pack(">hb", slot, 0) + varint(1) + varint(0) + b"\0")
        time.sleep(0.4)

    def closeWindow(self, window: int) -> None:
        self.send("container_close", varint(window))
        time.sleep(0.2)

    def mark(self) -> int:
        return len(self.packets)

    def since(self, mark: int, *names: str) -> list:
        return [(n, p) for n, p in self.packets[mark:] if not names or n in names]

    def waitFor(self, name: str, content: bytes = b"", timeout: float = 15, mark: int = 0):
        """The payload of the first ``name`` packet that contains ``content``; None after ``timeout``."""
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            for n, p in self.packets[mark:]:
                if n == name and content in p:
                    return p
            if self.error:
                return None
            time.sleep(0.05)
        return None

    def waitUntil(self, condition, timeout: float = 30) -> bool:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline and not self.error:
            if condition():
                return True
            time.sleep(0.05)
        return False

    def close(self) -> None:
        self.error = self.error or "closed by the test"
        try:
            self.socket.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        self.socket.close()
