"""Boot a real Minecraft server with the universal Feast and Famine jar and check it end to end.

Modelled on HungerBridge's ci/boot_test.py. Loaders: Fabric, Paper, Purpur and Folia.

Boot 1: fresh start in Balance, tier_1; on Fabric, mixins applied (FoodData is force-loaded by a
helper mod); a command block has operator level 2, not the console's; /reload keeps /faf; the /faf command set (state query/set with tiers, next query/set/roll/clear, settings,
info, debug, reload); honest transition warnings (warning first, change after the delay);
webhooks delivered to HungerNet Bot's real webhook app (optional); gameplay hooks (26.x); a bad
reload is refused; live evaluations on real ticks.

Boot 2: the restart resumes the exact persisted state, its memory (evaluations held) and its age
(so tier). Then a real player joins (ci/test_client.py): messages, titles, boss bar, sound, potion
effects, /faf settings, tab completion, and what eating and healing do in a famine.

    python ci/boot_test.py --loader paper --minecraft 26.4.1 --jar <faf jar> \\
        --java <jdk25>/bin/java --workdir boot-server --config autogen/FeastAndFamine

    python ci/boot_test.py --loader fabric --minecraft 26.4.1 --functional --jar <faf jar> \\
        --helper ci/boottest-mod/faf-boottest.jar --java <jdk25>/bin/java --workdir boot-server \\
        --config autogen/FeastAndFamine \\
        [--receiver-python <python with HungerNet Bot installed> --receiver ci/bot_receiver.py]

For 1.21.x: a JDK 21. On Fabric also --fooddata net.minecraft.class_1702 and no --functional (obfuscated
at runtime, so only mixin application is checked). See BUILDING.md. Exit code 0 = pass.
Standard library only (the optional receiver runs in its own Python).
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import uuid
from pathlib import Path

from test_client import Client, protocol

USER_AGENT = "FeastAndFamine-CI-boot-test/3.0"
ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
FORMAT = re.compile(r"§.")
NAMES = {"plenty": "Plenty", "balance": "Balance", "famine_1": "Famine I", "famine_2": "Famine II",
         "famine_3": "Famine III", "blight": "Blight"}
STATES = list(NAMES)


def getJson(url):
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)


def download(url, target):
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=300) as r, open(target, "wb") as out:
        shutil.copyfileobj(r, out)


def serverJarUrl(loader, mc):
    if loader in ("paper", "folia"):
        return getJson(f"https://fill.papermc.io/v3/projects/{loader}/versions/{mc}/builds/latest")["downloads"]["server:default"]["url"]
    if loader == "purpur":
        return f"https://api.purpurmc.org/v2/purpur/{mc}/latest/download"
    fabric = next(v["loader"]["version"] for v in getJson(f"https://meta.fabricmc.net/v2/versions/loader/{mc}")
                  if v["loader"].get("stable", True))
    installer = next(v["version"] for v in getJson("https://meta.fabricmc.net/v2/versions/installer") if v.get("stable"))
    return f"https://meta.fabricmc.net/v2/versions/loader/{mc}/{fabric}/{installer}/server/jar"


def vanillaJarUrl(mc):
    versions = getJson("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")["versions"]
    return getJson(next(v["url"] for v in versions if v["id"] == mc))["downloads"]["server"]["url"]


class Server:
    def __init__(self, workdir, java, props):
        self.lines = []
        self.log = open(workdir / "console.log", "a", encoding="utf-8")
        self.process = subprocess.Popen([java, "-Xmx2G", *props, "-jar", "server.jar", "nogui"], cwd=workdir,
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                        text=True, encoding="utf-8", errors="replace", bufsize=1)
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self):
        for line in self.process.stdout:
            clean = FORMAT.sub("", ANSI.sub("", line.rstrip("\n")))
            self.lines.append(clean)
            self.log.write(clean + "\n")
            self.log.flush()

    def send(self, command):
        self.process.stdin.write(command + "\n")
        self.process.stdin.flush()

    def mark(self):
        return len(self.lines)

    def waitFor(self, pattern, timeout, mark=0):
        regex = re.compile(pattern)
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            for line in self.lines[mark:]:
                if regex.search(line):
                    return line
            if self.process.poll() is not None:
                raise SystemExit(f"server exited with {self.process.returncode}")
            time.sleep(0.2)
        raise SystemExit(f"timed out after {timeout}s waiting for {pattern!r}")

    def run(self, command, expect, timeout=15):
        mark = self.mark()
        self.send(command)
        line = self.waitFor(expect, timeout, mark)
        time.sleep(0.5)
        return line, self.lines[mark:]

    def stop(self, timeout=120):
        if self.process.poll() is None:
            self.send("stop")
            try:
                self.process.wait(timeout)
            except subprocess.TimeoutExpired:
                self.process.kill()
        self.log.close()


FAILURES = []


def check(ok, message):
    print(("PASS " if ok else "FAIL ") + message, flush=True)
    if not ok:
        FAILURES.append(message)


def tail(line):
    return line.split("] ", 1)[-1].strip()


def food(server, workdir, label, expect_level, expect_exhaustion):
    mark = server.mark()
    (workdir / "faf-boottest-trigger").write_text(label)
    line = server.waitFor(rf"\[FAF-BOOTTEST\] FOOD {label} ", 10, mark)
    found = re.search(r"nutrition\(10\+4\)=(\d+) exhaustion\(1\.0\)=([\d.]+)", line)
    check(found and int(found.group(1)) == expect_level and abs(float(found.group(2)) - expect_exhaustion) < 1e-4,
          f"FoodData hooks in {label}: {tail(line)} (want {expect_level}, {expect_exhaustion})")


def commandBlock(server, command):
    """Runs ``command`` in a real command block; returns whether command blocks run on this server."""
    def place(cmd, expect):
        # Folia loads force-loaded chunks asynchronously: retry while the position is not loaded yet.
        deadline = time.monotonic() + 60
        while "not loaded" in server.run(cmd, f"{expect}|That position is not loaded", 30)[0]:
            if time.monotonic() > deadline:
                raise SystemExit(f"position never loaded for {cmd!r}")
            time.sleep(1)

    marker = f"cmdblock-ran-{uuid.uuid4().hex[:8]}"
    place("forceload add 0 0", r"force loaded|already|Marked|No chunks were marked")
    # 1.21.1 does not replace a command block with another one, so clear all three first.
    for position in ("0 101 0", "0 100 0", "1 101 0"):
        place(f"setblock {position} minecraft:air replace", r"Changed the block|Could not set")
    place(f'setblock 0 100 0 minecraft:command_block{{Command:"{command}"}} replace', r"Changed the block at 0, 100, 0")
    place(f'setblock 1 101 0 minecraft:command_block{{Command:"say {marker}"}} replace', r"Changed the block at 1, 101, 0")
    mark = server.mark()
    place("setblock 0 101 0 minecraft:redstone_block replace", r"Changed the block at 0, 101, 0")
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        if any(marker in l for l in server.lines[mark:]):
            time.sleep(1)
            return True
        time.sleep(0.3)
    return False


def prepare(cfg: Path, template: Path, receiver_port: int):
    """Copies the shipped folder and points its webhook at the local receiver; a short warning delay."""
    shutil.copytree(template, cfg)
    webhooks = cfg / "webhooks.yaml"
    text = webhooks.read_text(encoding="utf-8")
    on = text.replace("enabled: false", "enabled: true", 1) \
        .replace('"http://127.0.0.1:8000/webhook"', f'"http://127.0.0.1:{receiver_port}/webhook"', 1) \
        .replace('token: "CHANGE_ME"', 'token: "cross-secret"', 1)
    check(on != text and "enabled: true" in on, "webhooks.yaml prepared with the local receiver")
    webhooks.write_text(on, encoding="utf-8")
    settings = cfg / "settings.yaml"
    s = settings.read_text(encoding="utf-8")
    quick = re.sub(r"(?m)^  delay: .*$", "  delay: 3s", s, count=1)
    check(quick != s, "settings.yaml prepared with a 3s transition warning")
    settings.write_text(quick, encoding="utf-8")


PLAYER_SETTINGS = """
world: { initial-state: balance, evaluations: false }
transition-warnings: { enabled: false }
join: { enabled: true, delay-ticks: 20 }
bossbar: { enabled: true, progress: progression }
effects: { apply-interval-seconds: 1 }
"""
PLAYER_FAMINE = """
name: "Famine III"
color: "&4"
arrival: { chat: "{prefix}TEST-CHAT {player}", title: "TEST-TITLE", subtitle: "TEST-SUBTITLE", actionbar: "TEST-ACTIONBAR", sound: { id: "minecraft:block.bell.use" } }
join: "TEST-JOIN"
warning: { messages: "TEST-WARNING" }
bossbar: { text: "TEST-BAR", color: red, overlay: notched_10 }
effects:
  exhaustion-multiplier: 1.0
  nutrition-multiplier: 0.4
  saturation-multiplier: 0.5
  regeneration-multiplier: 0
  hunger-drain-per-minute: 0
  potion-effects: [ { effect: "minecraft:luck", amplifier: 0, show-particles: false, show-icon: true } ]
"""


def playerChecks(server, cfg: Path, port: int, spec: dict):
    """A real player: messages, boss bar, potion effects, /faf settings, eating and healing."""
    (cfg / "settings.yaml").write_text(PLAYER_SETTINGS, encoding="utf-8")
    (cfg / "states" / "famine_3.yaml").write_text(PLAYER_FAMINE, encoding="utf-8")
    server.run("faf reload", r"Configuration reloaded")
    server.run("faf state set blight", r"World state: .* -> Blight|Blight")
    server.run("faf state set balance", r"World state: Blight -> Balance")
    c = Client(port, spec)
    try:
        if not c.joined.wait(60):
            check(False, f"a player joins ({c.error})")
            return
        name = c.name
        joined = c.waitFor("system_chat", b"Balance", 20)
        check(joined is not None, f"the join message reaches the player ({c.error})")
        if c.error:
            return
        check(c.waitFor("boss_event", b"Balance") is not None, "the boss bar is shown on joining")
        check(b"bossbar" in (c.suggestions("/faf settings ") or b""), "tab completion works for a player")
        mark = c.mark()
        c.command("faf state query")
        check(c.waitFor("system_chat", b"Lasted", mark=mark) is not None, "a player can use /faf state query")
        c.command("faf state set plenty")
        time.sleep(1.5)
        check(not any("Balance -> Plenty" in l for l in server.lines[-20:]), "a player without permission cannot use /faf state set")

        def give(item):
            server.run(f"give {name} minecraft:{item}", r"Gave 1")   # into the selected slot; Folia has no /item

        def hungry(food):
            """Lowers the player's food to at most ``food`` with no saturation left."""
            server.send(f"effect give {name} minecraft:hunger 60 255 true")
            ok = c.waitUntil(lambda: c.food is not None and c.food <= food and c.saturation == 0, 60)
            server.send(f"effect clear {name} minecraft:hunger")
            time.sleep(1)
            check(ok, f"the player is hungry (food {c.food}, saturation {c.saturation})")

        def eat(food, saturation, where, item="bread"):   # bread: 5 hunger, 6 saturation
            before = c.food
            give(item)
            c.useItem()
            c.waitUntil(lambda: c.food > before, 10)
            time.sleep(0.5)
            check(c.food - before == food and abs(c.saturation - saturation) < 0.11,
                  f"{item} in {where}: +{c.food - before} hunger, {c.saturation:.2f} saturation (want +{food}, {saturation})")

        server.send(f"gamemode survival {name}")
        server.send("difficulty easy")
        hungry(8)
        eat(5, 6.0, "Balance (x1)")

        mark = c.mark()
        server.run("faf state set famine_3", r"World state: Balance -> Famine III")
        for packet, text in (("system_chat", b"TEST-CHAT"), ("set_title_text", b"TEST-TITLE"), ("set_subtitle_text", b"TEST-SUBTITLE"),
                             ("set_action_bar_text", b"TEST-ACTIONBAR"), ("boss_event", b"TEST-BAR")):
            check(c.waitFor(packet, text, 5, mark) is not None, f"the arrival sends {packet}")
        check(any(name.encode() in p for _, p in c.since(mark, "system_chat")), "{player} is the player's name")
        check(c.waitFor("sound", b"", 5, mark) is not None, "the arrival plays its sound")
        check(c.waitFor("update_mob_effect", b"", 5, mark) is not None, "the state's potion effect is applied")

        hungry(8)
        eat(2, 3.0, "a famine (nutrition x0.4, saturation x0.5)")
        # 6 hunger, 14.4 saturation: more than the food bar holds, so the order of scaling and capping shows.
        hungry(8)
        eat(2, min(7.2, c.food + 2), "a famine (nutrition x0.4, saturation x0.5)", "golden_carrot")

        # Natural healing is off and costs nothing. Fill the bar (x0.4), then hurt the player.
        for _ in range(8):
            if c.food < 20:
                server.send(f"effect give {name} minecraft:saturation 1 20 true")
                time.sleep(0.5)
        check(c.food == 20, f"the food bar is full ({c.food})")
        time.sleep(1.5)
        server.run(f"damage {name} 6 minecraft:generic", r"Applied")
        time.sleep(1)
        # If the healing were still paid for, it would use up all saturation (20 at most) within 7
        # seconds and then the food bar. (The client is only told when the food level changes.)
        health = c.health
        time.sleep(14)
        check(c.health == health and c.food == 20, f"regeneration x0: no healing ({health} -> {c.health}) and no hunger for it (food {c.food})")

        mark = c.mark()
        c.command("faf settings bossbar false")
        check(c.waitUntil(lambda: any(p[16:17] == b"\x01" for _, p in c.since(mark, "boss_event")), 5),
              "/faf settings bossbar false hides the bar at once")
        c.command("faf settings bossbar true")
        check(c.waitFor("boss_event", b"TEST-BAR", 5, mark) is not None, "/faf settings bossbar true shows it again")

        mark = c.mark()
        server.run("faf state set balance", r"World state: Famine III -> Balance")
        check(c.waitFor("remove_mob_effect", b"", 5, mark) is not None, "the potion effect ends with its state")
        check(c.waitUntil(lambda: c.health > health, 15), f"natural healing is back in Balance ({health} -> {c.health})")
        check(c.error is None, f"the player stayed connected ({c.error})")
    finally:
        c.close()
    time.sleep(1)
    c = Client(port, spec)   # the same person again: a new player object needs its own boss bar
    try:
        check(c.joined.wait(60) and c.waitFor("boss_event", b"Balance") is not None, f"the boss bar returns after a reconnect ({c.error})")
    finally:
        c.close()


def quickBalancing(cfg: Path, originals: dict):
    """Every state reconsiders each second. Written as exact chances, the form every file had up to 1.0-dev.8."""
    f = cfg / "balancing.yaml"
    originals[f] = f.read_text(encoding="utf-8")
    tiers = "  tiers: { tier_2: 31m, tier_3: 1h 12m }\n"
    worse = {"balance": "plenty", "famine_1": "famine_2", "famine_2": "famine_3", "famine_3": "blight"}
    text = ""
    for state in STATES:
        text += f"{state}:\n  evaluation: 1s\n  change: {{ start: 9.5%, rise: 2.4%, max: 23.8% }}\n"
        if state in worse:
            back = "famine_1" if state == "balance" else "balance"
            text += f"  to: {{ {back}: 50%, {worse[state]}: 50% }}\n"
        if state in ("plenty", "balance"):
            text += tiers
    f.write_text(text, encoding="utf-8")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--loader", required=True, choices=["fabric", "paper", "purpur", "folia"])
    p.add_argument("--minecraft", required=True)
    p.add_argument("--jar", type=Path, required=True)
    p.add_argument("--helper", type=Path, help="the helper mod (Fabric only)")
    p.add_argument("--java", required=True)
    p.add_argument("--workdir", type=Path, required=True)
    p.add_argument("--config", type=Path, default=Path("autogen/FeastAndFamine"), help="the shipped config folder")
    p.add_argument("--receiver-python")
    p.add_argument("--receiver", type=Path)
    p.add_argument("--fooddata", default="net.minecraft.world.food.FoodData")
    p.add_argument("--functional", action="store_true", help="FoodData has Mojang names at runtime (Fabric 26.x)")
    p.add_argument("--port", type=int, default=25599)
    p.add_argument("--receiver-port", type=int, default=18765, help="where the webhooks go (give each parallel run its own)")
    a = p.parse_args()

    work = a.workdir.resolve()
    if work.exists():
        shutil.rmtree(work)
    fabric = a.loader == "fabric"
    if fabric and not a.helper:
        raise SystemExit("--helper is needed on Fabric")
    mods = work / ("mods" if fabric else "plugins")
    mods.mkdir(parents=True)
    print(f"{a.loader} {a.minecraft}", flush=True)
    download(serverJarUrl(a.loader, a.minecraft), work / "server.jar")
    (work / "eula.txt").write_text("eula=true\n")
    (work / "server.properties").write_text(f"server-ip=127.0.0.1\nserver-port={a.port}\nonline-mode=false\n"
                                            "view-distance=4\nsimulation-distance=4\npause-when-empty-seconds=-1\n"
                                            "enable-command-block=true\nspawn-protection=0\nallow-flight=true\n"
                                            "white-list=false\nenforce-whitelist=false\n")
    shutil.copy(a.jar, mods / a.jar.name)
    if fabric:
        shutil.copy(a.helper, mods / a.helper.name)

    cfg = work / ("config" if fabric else "plugins") / "FeastAndFamine"
    cfg.parent.mkdir(parents=True, exist_ok=True)
    prepare(cfg, a.config, a.receiver_port)

    receiver = None
    if a.receiver_python:
        receiver = subprocess.Popen([a.receiver_python, str(a.receiver), str(a.receiver_port)], stdout=subprocess.PIPE,
                                    stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        print("receiver:", receiver.stdout.readline().strip(), flush=True)

    props = [] if not fabric else [f"-Dfaf.boottest.fooddata={a.fooddata}"] + (["-Dfaf.boottest.functional=true"] if a.functional else [])

    vanilla = work / "vanilla" / "server.jar"
    vanilla.parent.mkdir()
    download(vanillaJarUrl(a.minecraft), vanilla)
    if fabric:   # its launcher asks launchermeta.mojang.com otherwise
        seeded = work / ".fabric" / "server" / f"{a.minecraft}-server.jar"
        seeded.parent.mkdir(parents=True)
        shutil.copy(vanilla, seeded)
    spec = protocol(vanilla, a.java, work / "vanilla" / "reports")
    print(f"protocol {spec['version']}", flush=True)

    # ---------------- boot 1 ----------------
    s = Server(work, a.java, props)
    try:
        s.waitFor(r"Done \(", 900)
        s.waitFor(r"\[FeastAndFamine\] Enabled \(", 60)   # on Fabric, on the first tick; the last line of the start
        boot = "\n".join(s.lines)
        check("No saved world; starting in Balance / Settled" in boot, "fresh start in Balance, tier_1 (Settled)")
        enabled = next((l for l in s.lines if "Enabled (" in l), "")
        platform = "folia" if a.loader == "folia" else "fabric" if fabric else "paper"
        check(f"Enabled ({platform}, Minecraft {a.minecraft}," in enabled, f"runs as {platform}: {tail(enabled)}")
        if fabric:
            check("[FAF-BOOTTEST] FoodData loaded with mixins" in boot, "FoodData class loads with FoodDataMixin applied")
        mixin_errors = [l for l in s.lines if re.search(r"(?i)mixin.*(error|fail)|InvalidInjection|feastandfamine.*Exception", l)]
        check(not mixin_errors, f"no mixin/injection errors during boot {mixin_errors[:3]}")
        legacy = [l for l in s.lines if "is not a known setting" in l or "is missing" in l]
        check(not legacy, f"the shipped folder loads without warnings {legacy[:3]}")

        _, out = s.run("faf state query", r"Lasted")
        check(any("Balance" in l and "Settled" in l for l in out), "`/faf state query` shows state, tier and age")
        if a.functional:
            food(s, work, "balance", 14, 1.0)

        # A command block has operator level 2 (and no entity): state-set yes, reload (level 3) no.
        ran = commandBlock(s, "faf reload")
        check(not any("Configuration reloaded" in l for l in s.lines), "a command block cannot use /faf reload")
        if ran:
            ran = commandBlock(s, "faf state set blight")
            check(ran and any(re.search(r"World state: Balance -> Blight \(admin-set by (?!Server)", l) for l in s.lines),
                  "a command block can use /faf state set")
            s.run("faf state set balance", r"World state: Blight -> Balance")
        else:
            print("SKIP command blocks do not run on this server", flush=True)

        if a.loader != "folia":   # Folia has no /reload
            s.run("minecraft:reload" if not fabric else "reload", r"Reloading")
            time.sleep(5)
            _, out = s.run("faf state query", r"Lasted|Unknown or incomplete command")
            check(any("Lasted" in l for l in out), "/faf still works after /reload")

        line, _ = s.run("faf state set plenty", r"World state: Balance -> Plenty \(admin-set by")
        check(True, "`/faf state set plenty`: " + tail(line))
        if a.functional:
            time.sleep(0.5)
            food(s, work, "plenty", 15, 0.8)

        line, _ = s.run("faf state set plenty tier_2", r"Plenty moved to Waning \(tier_2\)")
        check(True, "`/faf state set <state> <tier>` moves the tier (the bot posts it): " + tail(line))
        _, out = s.run("faf state query", r"Lasted")
        check(any("Plenty" in l and "Waning" in l for l in out), "the query shows the new tier")
        _, balance = s.run("faf balance", r"Long-run averages")
        ages = next((m for m in (re.search(r"Plenty\W+about .*older at (.+?) and (.+?) \(", l) for l in balance) if m), None)
        check(ages is not None, "`/faf balance` reports what the balancing adds up to")
        tier3 = ages.group(2) if ages else "?"
        check(any(re.search(rf"Tier\W+tier_2, tier_3 at {re.escape(tier3)} of age", l) for l in out),
              f"the tier follows age: admin tier_2 makes Plenty as old as tier_2 ({ages.group(1) if ages else '?'}), "
              f"and tier_3 begins at {tier3}, as `/faf balance` says")

        line, out = s.run("faf state set famine_2", r"World state: Plenty -> Famine II")
        check(any("admin override" in l for l in out), "an off-graph set is allowed and called an admin override")
        line, _ = s.run("faf state set famine_2 tier_2", r"Famine II has no tiers")
        check(True, "famines have no tiers: " + tail(line))
        s.run("faf state set balance 3", r"World state: Famine II -> Balance")
        _, out = s.run("faf state query", r"Lasted")
        check(any("Balance" in l and "Crossroads" in l for l in out), "a tier by number on entering a state")

        line, out = s.run("faf state next query", r"No change is pending")
        check(not any("A change is coming" in l for l in out), "`/faf state next query` explains and decides nothing")

        mark = s.mark()
        s.send("faf state next set famine_1")
        s.waitFor(r"A change is coming: Balance -> Famine I in 3s", 10, mark)
        warned_at = time.monotonic()
        check(not any("World state: Balance -> Famine I" in l for l in s.lines[mark:]), "the warning comes before the change")
        s.waitFor(r"World state: Balance -> Famine I \(admin-next by", 15, mark)
        waited = time.monotonic() - warned_at
        check(2.0 <= waited <= 8.0, f"`/faf state next set` changes after the warning delay ({waited:.1f}s, want ~3s)")
        if a.functional:
            time.sleep(0.5)
            food(s, work, "famine_1", round(4 * 0.9) + 10, 1.2)

        line, _ = s.run("faf state next roll", r"Rolled (Balance|Famine II) from where Famine I leads")
        check(True, "`/faf state next roll`: " + tail(line))
        line, _ = s.run("faf state next clear", r"Cancelled the pending change")
        check(True, "`/faf state next clear` cancels it")
        time.sleep(4)
        _, out = s.run("faf state query", r"Lasted")
        check(any("State" in l and "Famine I" in l for l in out), "a cleared change does not happen")
        check(not any(re.search(r"State.*Famine I\W+\w", l) for l in out), "a famine shows no tier")

        _, out = s.run("faf state advance", r"(Incorrect argument for command|Unknown state command)")
        check(True, "`/faf state advance` is gone")
        _, out = s.run("faf settings", r"Only players have settings")
        check(True, "`/faf settings` is per player")
        _, out = s.run("faf info", r"Can become")
        check(any("Famine I" in l for l in out), "`/faf info` shows the current state")
        _, out = s.run("faf debug", r"Chance now")
        check(any("Next evaluation" in l for l in out) and any("Leads to" in l for l in out),
              "`/faf debug` prints the evaluation schedule and where the state leads")
        line, _ = s.run("faf debug evaluate", r"Evaluation\s+#\d+ in")
        check(True, "`/faf debug evaluate` runs a real evaluation")
        s.run("faf state next clear", r"(Cancelled|No change is pending)")
        line, _ = s.run("faf debug webhook", r"(?i)webhook", 20)
        check(True, "`/faf debug webhook`: " + tail(line))

        # A bad reload keeps the previous configuration.
        settings = cfg / "settings.yaml"
        good = settings.read_text(encoding="utf-8")
        settings.write_text(good.replace("apply-interval-seconds: 5", "apply-interval-seconds: banana", 1), encoding="utf-8")
        s.run("faf reload", r"Reload failed; keeping the previous configuration")
        check(True, "an invalid settings.yaml is refused on reload and the previous configuration kept")
        settings.write_text(good, encoding="utf-8")

        # Live evaluations on real server ticks: one per second.
        originals = {}
        quickBalancing(cfg, originals)
        _, out = s.run("faf balance check", r"Nothing was applied")
        check(any("used as written" in l for l in out), "`/faf balance check` reads the files on disk without applying them")
        s.run("faf reload", r"Configuration reloaded")
        check(True, "a valid reload applies the new evaluation timing")
        before = len(s.lines)
        time.sleep(15)
        for f, text in originals.items():
            f.write_text(text, encoding="utf-8")
        s.run("faf reload", r"Configuration reloaded")
        time.sleep(4)   # let a change that was already announced finish
        changes = sum(1 for l in s.lines[before:] if re.search(r"World state: .+ -> ", l))
    finally:
        s.stop()
    check(s.process.returncode == 0, f"server 1 stopped cleanly (exit {s.process.returncode})")

    state_file = next(work.glob("**/feastandfamine/state.json"))
    saved = json.loads(state_file.read_text(encoding="utf-8"))
    print("   state.json:", {k: saved.get(k) for k in ("state", "evaluations_held", "evaluation_count",
                                                       "total_active_ticks", "pending")}, flush=True)
    check(saved["format"] == 3, "state.json is format 3")
    check("phase" not in saved and "tier" not in saved, "the tier is derived from the state's age, not stored")
    # Nothing is evaluated during the 3 s warning before a change, and how many changes come is chance.
    evaluated = saved["evaluation_count"]
    check(evaluated >= 1 and evaluated + 3 * changes >= 10,
          f"evaluations happened on real ticks ({evaluated} in ~15 s at 1 s, with {changes} changes of 3 s each)")
    check(not any(k in saved for k in ("seed", "rng_seed", "next_state")), "no future outcome is stored")

    if receiver:
        try:
            out, _ = receiver.communicate(timeout=10)
        except subprocess.TimeoutExpired:
            receiver.kill()
            out, _ = receiver.communicate()
        print("   receiver:\n      " + "\n      ".join(out.strip().splitlines()), flush=True)
        embeds = [l for l in out.splitlines() if l.startswith("EMBED ")]
        check("DONE" in out and "TIMEOUT" not in out, "HungerNet Bot received state, tier and warning webhooks")
        check(any(l.startswith("EMBED state") and "Plenty" in l for l in embeds),
              "HungerNet Bot built the state embed from the in-game webhook")
        check(any(l.startswith("EMBED tier") and "Waning" in l for l in embeds),
              "HungerNet Bot built the tier embed (`/faf state set plenty tier_2`)")
        warning = out[out.find("EMBED warning"):].split("\nEMBED ")[0] if "EMBED warning" in out else ""
        check(warning and "Famine" not in warning, "the warning embed does not reveal where the world is heading")
        check(any(l.startswith("WORLD {") for l in out.splitlines()),
              "HungerNet Bot stored the reported world")

    # ---------------- boot 2 ----------------
    s = Server(work, a.java, props)
    try:
        s.waitFor(r"Done \(", 600)
        s.waitFor(r"\[FeastAndFamine\] (No saved world|Resumed)", 60)
        boot = "\n".join(s.lines)
        resumed = re.search(r"Resumed (.+?)(?: / (.+?))? \(age", boot)
        want = NAMES.get(str(saved["state"]).lower(), str(saved["state"]))
        check(bool(resumed) and resumed.group(1) == want,
              f"restart resumes the exact state: {resumed.group(0) if resumed else 'no Resumed line'} (saved {want})")
        _, out = s.run("faf debug", r"Chance now")
        held = saved["evaluations_held"]
        check(any(re.search(rf"State\s+{re.escape(saved['state'])}\b.*\(held {held};", l) for l in out),
              f"restart resumes the state's memory (held {held})")
        playerChecks(s, cfg, a.port, spec)
    finally:
        s.stop()
    check(s.process.returncode == 0, f"server 2 stopped cleanly (exit {s.process.returncode})")
    errors = [l for l in (work / "console.log").read_text(encoding="utf-8").splitlines()
              if re.search(r"FeastAndFamine|feastandfamine", l) and re.search(r"ERROR|Exception", l)
              and "Webhook " not in l   # the one-shot receiver has exited; later deliveries fail by design
              and "Reload failed" not in l and "  settings.yaml" not in l]
    check(not errors, f"no Feast and Famine errors in the console {errors[:3]}")
    print(f"\n{'ALL PASSED' if not FAILURES else str(len(FAILURES)) + ' FAILED'} ({a.loader} {a.minecraft})", flush=True)
    return 1 if FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
