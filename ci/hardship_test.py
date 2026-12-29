"""Hardship on a real server with a real player: the champion of a Blight (set, query, roll, warning,
arrival at the world spawn, color, totem, loot), midnight, Blighted Creatures, surges, golden
apples, unique weapons, a champion that exists only as a file, and a restart in the middle of a fight.

    python ci/hardship_test.py --loader paper --minecraft 26.4.1 --jar <faf jar> \\
        --java <jdk25>/bin/java --workdir hardship-server --config autogen/FeastAndFamine

Chances and waits are shortened in a copy of the shipped configuration. Folia has no /data, /team and
/damage, so there only what the mod and the client report is checked. Exit code 0 = pass.
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import boot_test as bt
from boot_test import Server, check, download, serverJarUrl, vanillaJarUrl
from test_client import Client, protocol

IDS = ["starved", "withered_archer", "hollow", "drowned_king", "barren_gale", "mirage"]
SETTINGS = """
world: { initial-state: balance, evaluations: false }
transition-warnings: { enabled: false }
bossbar: { enabled: true, progress: progression }
"""
NEW_CHAMPION = """
enabled: true
name: "&aThe File"
mob: "minecraft:husk"
color: green
weight: 0
health: 40
abilities: {}
arrival: { chat: "{champion} is here" }
"""


def edit(path: Path, *changes):
    text = path.read_text(encoding="utf-8")
    for pattern, new in changes:
        text, n = re.subn(pattern, new, text, count=1, flags=re.M)
        if n != 1:
            raise SystemExit(f"{path.name}: nothing matches {pattern!r}")
    path.write_text(text, encoding="utf-8")


def configure(cfg: Path):
    (cfg / "settings.yaml").write_text(SETTINGS, encoding="utf-8")
    edit(cfg / "hardship.yaml",
         (r"^  chance: 75%", "  chance: 0%"),   # the test decides
         (r"^  warning: 2m", "  warning: 4s"),
         (r"^  transition: 20s", "  transition: 4s"),
         (r"^  blight: \{.*\}", "  blight: { blighted: 100%, illusioners: 0% }"),
         (r"^  chance-per-minute: 6%", "  chance-per-minute: 0%"))
    edit(cfg / "champions" / "barren_gale.yaml", (r"^  chance: 50%", "  chance: 100%"))
    edit(cfg / "loot.yaml", (r"^(\s*)chance: 10%", r"\1chance: 100%"))
    (cfg / "champions" / "file_only.yaml").write_text(NEW_CHAMPION, encoding="utf-8")


def receiver(path: Path):
    """Keeps every webhook, one JSON body per line; returns the port and the list of bodies."""
    bodies = []

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            bodies.append(body)
            with path.open("a", encoding="utf-8") as f:
                f.write(json.dumps(body) + "\n")
            self.send_response(200)
            self.send_header("Content-Length", "0")
            self.end_headers()

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server.server_port, bodies


def daytime(s):
    """The time of day; the command's spelling differs per version."""
    for command in ("time query daytime", "time query day", "time query minecraft:overworld"):
        _, out = s.run(command, r"The time is|time is|nknown or incomplete|ncorrect argument|\d+", 10)
        m = next((m for m in (re.search(r"(?:time|day\w*|clock).*?(\d+)", l) for l in out if "time query" not in l and "HERE" not in l) if m), None)
        if m:
            return int(m.group(1)) % 24000
    return None


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--loader", required=True, choices=["fabric", "paper", "purpur", "folia"])
    p.add_argument("--minecraft", required=True)
    p.add_argument("--jar", type=Path, required=True)
    p.add_argument("--java", required=True)
    p.add_argument("--workdir", type=Path, required=True)
    p.add_argument("--config", type=Path, default=Path("autogen/FeastAndFamine"))
    p.add_argument("--port", type=int, default=25598)
    a = p.parse_args()
    work = a.workdir.resolve()
    if work.exists():
        shutil.rmtree(work)
    fabric, folia = a.loader == "fabric", a.loader == "folia"
    mods = work / ("mods" if fabric else "plugins")
    mods.mkdir(parents=True)
    download(serverJarUrl(a.loader, a.minecraft), work / "server.jar")
    (work / "eula.txt").write_text("eula=true\n")
    (work / "server.properties").write_text(f"server-ip=127.0.0.1\nserver-port={a.port}\nonline-mode=false\nview-distance=5\nallow-flight=true\n"
                                            "simulation-distance=5\npause-when-empty-seconds=-1\nspawn-protection=0\nlevel-seed=42\n"
                                            "difficulty=normal\nwhite-list=false\nenforce-whitelist=false\nenforce-secure-profile=false\n")
    shutil.copy(a.jar, mods / a.jar.name)
    cfg = work / ("config" if fabric else "plugins") / "FeastAndFamine"
    cfg.parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(a.config, cfg)
    configure(cfg)
    port, webhooks = receiver(work / "webhooks.jsonl")
    edit(cfg / "webhooks.yaml", (r"^(\s*)enabled: false", r"\1enabled: true"), (r"http://127\.0\.0\.1:8000/webhook", f"http://127.0.0.1:{port}/webhook"),
         ("CHANGE_ME", "test"))
    vanilla = work / "vanilla" / "server.jar"
    vanilla.parent.mkdir()
    download(vanillaJarUrl(a.minecraft), vanilla)
    if fabric:
        seeded = work / ".fabric" / "server" / f"{a.minecraft}-server.jar"
        seeded.parent.mkdir(parents=True)
        shutil.copy(vanilla, seeded)
    spec = protocol(vanilla, a.java, work / "vanilla" / "reports")

    def data(selector, path=""):
        _, out = s.run(f"data get entity {selector} {path}".strip(), r"has the following entity data|No entity was found|Found no elements|nknown|ncorrect", 10)
        return next((l.split("entity data: ", 1)[1] for l in out if "entity data: " in l), "")

    def query():
        _, out = s.run("faf champion query", r"Blight|Called|will appear|is here|appeared|defeated", 10)
        return " ".join(out)

    def join():
        c = Client(a.port, spec)
        if not c.joined.wait(60):
            raise SystemExit(f"the player could not join: {c.error}")
        time.sleep(1)
        s.send(f"gamemode survival {c.name}")
        s.send(f"effect give {c.name} minecraft:resistance 100000 4 true")
        return c

    # ---------------- boot 1 ----------------
    s = Server(work, a.java, [])
    c = None
    try:
        s.waitFor(r"Done \(", 900)
        s.waitFor(r"\[FeastAndFamine\] Enabled \(", 60)
        warned = [l for l in s.lines if "it is left out" in l or "is not a known setting" in l]
        check(not warned, f"this Minecraft version has everything the configuration names {warned[:4]}")
        c = join()

        # --- the champion of a Blight
        mark = c.mark()
        s.run("faf champion set starved", r"there is none")
        check(True, "a champion can only be set during a Blight")
        s.run("faf state set blight", r"World state: Balance -> Blight")
        check("no champion" in query(), "a Blight can come without a champion")
        s.run("faf champion roll", r"will appear at the world spawn in")
        s.run("faf champion set nobody", r"There is no champion nobody")
        line, _ = s.run("faf champion set barren_gale", r"will appear at the world spawn in")
        check("Barren Gale" in line, "`/faf champion set`: " + bt.tail(line))
        check("Barren Gale" in query(), "`/faf champion query` names it")
        check(c.waitFor("set_title_text", b"Get ready", 10, mark) is not None, "players are told to get ready")
        check(not any("has appeared" in l for l in s.lines), "the warning comes before the champion")
        s.waitFor(r"The champion barren_gale has appeared at the world spawn", 40)
        check(c.waitFor("boss_event", b"Barren Gale", 10, mark) is not None, "its boss bar is shown")
        time.sleep(1)
        here = query()
        check("is here" in here, "`/faf champion query` tells where it is: " + bt.tail(here)[-90:])
        s.run("faf champion roll", r"already had its champion")
        check(True, "there is only one champion per Blight")
        gale = "@e[tag=faf.champion.barren_gale,limit=1]"
        if not folia:
            nbt = data(gale)
            check("breeze" in s.run(f"data get entity {gale}", r"entity data|No entity")[0].lower() or "Barren Gale" in nbt, "it is in the world")
            check("Glowing: 1b" in nbt, "it glows")
            check("totem_of_undying" in nbt, "it holds a Totem of Undying")
            _, out = s.run("team list faf_yellow", r"Team|team", 10)
            check(any("1 member" in l for l in out), f"its outline is yellow: {bt.tail(out[-1])}")
            _, out = s.run(f"attribute {gale} minecraft:{'generic.' if a.minecraft == '1.21.1' else ''}follow_range get", r"value|Value|is \d", 10)
            check(any("64" in l for l in out), f"it hunts from 64 blocks: {bt.tail(out[-1])}")

            # It cannot be killed at once; the totem saves it, and then it can die.
            def health():
                m = re.search(r"([\d.]+)f", data(gale, "Health"))
                return float(m.group(1)) if m else 0
            full = health()
            s.run(f"damage {gale} 1000 minecraft:player_attack by {c.name}", r"Applied")
            check(0.7 * full <= health() < full, f"one hit takes a fifth at most ({full} -> {health()})")
            popped = False
            for _ in range(40):
                time.sleep(0.4)
                s.run(f"damage {gale} 1000 minecraft:player_attack by {c.name}", r"Applied|No entity|invulnerable|nvulnerable")
                if "totem_of_undying" not in data(gale):
                    popped = True
                    break
            check(popped and health() > 0, f"its totem saves it once (health {health()})")
            for _ in range(40):
                if not data(gale, "Health"):
                    break
                time.sleep(0.6)
                s.run(f"damage {gale} 1000 minecraft:player_attack by {c.name}", r"Applied|No entity|nvulnerable")
            check("has been defeated" in query(), "it can be defeated")
            inv = data(c.name, "Inventory")
            ground = data("@e[type=item,nbt={Item:{id:\"minecraft:mace\"}},limit=1]")
            check(re.search(r"wind_burst\"?: 5", inv + ground) is not None, "it drops a mace with Wind Burst V")

        # --- weapons
        s.run(f"faf champion weapon drowned_king {c.name}", r"receives")
        time.sleep(1)
        if not folia:
            inv = data(c.name, "Inventory")
            check(re.search(r"riptide\"?: 5", inv) is not None and "champion:drowned_king" in inv, "`/faf champion weapon` gives a trident with Riptide V")

        # --- midnight
        _, out = s.run("faf debug hardship", r"Playing")
        check(any("held at midnight" in l for l in out), "the sky is held at midnight")
        if not folia:
            t = daytime(s)
            check(t is not None and abs(t - 18000) <= 40, f"it is midnight ({t})")

        # --- Blighted Creatures
        def blighted():
            _, out = s.run("faf debug hardship", r"Playing")
            m = next((m for m in (re.search(r"(\d+) Blighted, \d+ champion", l) for l in out) if m), None)
            return int(m.group(1)) if m else 0
        deadline = time.monotonic() + 90
        while blighted() == 0 and time.monotonic() < deadline:
            time.sleep(2)
        n = blighted()
        check(n > 0, f"natural spawns become Blighted Creatures ({n})")
        if not folia:
            who = "@e[tag=faf.blighted,limit=1]"
            check("Blighted" in data(who), "they are named")
            _, out = s.run(f"attribute {who} minecraft:{'generic.' if a.minecraft == '1.21.1' else ''}follow_range get", r"value|Value|is \d|No entity", 10)
            # Minecraft adds a few percent at random to every mob.
            m = re.search(r"is ([\d.]+)", out[-1]) or re.search(r"is ([\d.]+)", " ".join(out))
            check(m is not None and 50 < float(m.group(1)) < 80, f"they hunt from about 64 blocks: {bt.tail(out[-1])}")

        # --- surge
        mark = c.mark()
        s.run("faf surge start", r"The surge begins")
        check(c.waitFor("boss_event", b"Blight Surge", 5, mark) is not None, "a surge shows its boss bar")
        s.run("faf surge query", r"running for another")
        s.run("faf surge stop", r"The surge is over")
        check(True, "`/faf surge start|query|stop`")

        # --- every champion fights for a while, one of them known only from a file
        s.run("faf champion spawn file_only", r"Calling The File")
        time.sleep(1)
        check("The File" in query(), "a new file in champions/ is a new champion")
        for i in IDS:
            s.run(f"faf champion spawn {i} {c.name}", r"Calling")
        time.sleep(30)
        called = query().count("Called by an admin")
        check(called >= 5, f"champions called by an admin are here ({called}; they may kill each other)")
        if not folia:
            for i in IDS + ["file_only"]:
                s.send(f"kill @e[tag=faf.champion.{i}]")
        time.sleep(1)

        # --- morning
        s.run("faf state set balance", r"World state: Blight -> Balance")
        time.sleep(7)
        if not folia:
            t = daytime(s)
            check(t is not None and 1000 <= t <= 1300, f"it is morning after the Blight ({t})")
        _, out = s.run("faf debug hardship", r"Playing")
        check(any("the world's own time" in l for l in out), "time passes again")

        # --- golden apples
        s.run("faf state set plenty", r"World state: Balance -> Plenty")
        if not folia:
            s.send("gamerule randomTickSpeed 3000" if a.minecraft.startswith("1.21.1") and a.minecraft != "1.21.11" else "gamerule random_tick_speed 3000")
            s.send("kill @e[type=item]")
            s.run(f"execute at {c.name} run fill ~-14 ~20 ~-14 ~14 ~24 ~14 minecraft:oak_leaves[distance=7,persistent=false]", r"filled")
            time.sleep(6)
            _, golden = s.run('execute if entity @e[type=item,nbt={Item:{id:"minecraft:golden_apple"}}]', r"Test passed|Test failed", 10)
            _, plain = s.run('execute if entity @e[type=item,nbt={Item:{id:"minecraft:apple"}}]', r"Test passed|Test failed", 10)
            check(any("passed" in l for l in golden) and any("failed" in l for l in plain), f"decaying leaves drop golden apples: {bt.tail(golden[-1])}")
            s.send("gamerule randomTickSpeed 3" if a.minecraft == "1.21.1" else "gamerule random_tick_speed 3")
            # --- worth nothing extra
            s.run(f"execute at {c.name} run setblock ~4 ~ ~ minecraft:spawner{{SpawnData:{{entity:{{id:\"minecraft:husk\"}}}},Delay:10,MinSpawnDelay:20,MaxSpawnDelay:40,"
                  "RequiredPlayerRange:32,SpawnCount:4,SpawnRange:4,MaxNearbyEntities:20}", r"Changed the block")
            s.send("time set midnight")
            husks = lambda tag: any("passed" in l for l in s.run(f"execute if entity @e[type=minecraft:husk{tag}]", r"Test passed|Test failed", 10)[1])
            deadline = time.monotonic() + 40
            while not husks("") and time.monotonic() < deadline:
                time.sleep(1)
            check(husks(",tag=faf.artificial") and not husks(",tag=!faf.artificial"), "mobs from spawners are marked as worth nothing extra")
        mark = c.mark()
        c.command("faf bounties")
        check(c.waitFor("system_chat", b"Three", 5, mark) is not None or c.waitFor("system_chat", b"/", 1, mark) is not None, "a player can look at their bounties")

        # --- a restart in the middle of a champion's visit
        s.run("faf state set blight", r"World state: Plenty -> Blight")
        s.run("faf champion set starved", r"will appear")
        s.waitFor(r"The champion starved has appeared", 40)
        check(c.error is None, f"the player stayed connected ({c.error})")
        c.close()
        c = None
        time.sleep(2)
    finally:
        if c:
            c.close()
        s.stop()
    check(s.process.returncode == 0, f"server 1 stopped cleanly (exit {s.process.returncode})")

    # ---------------- boot 2 ----------------
    s = Server(work, a.java, [])
    c = None
    try:
        s.waitFor(r"Done \(", 600)
        s.waitFor(r"\[FeastAndFamine\] Enabled \(", 60)
        c = join()
        time.sleep(4)
        here = query()
        check("Starved" in here and "is here" in here, "after a restart the same champion is still here: " + bt.tail(here)[-90:])
        s.run("faf champion roll", r"already had its champion")
        check(c.waitFor("boss_event", b"Starved", 10) is not None, "its boss bar returns")
        if not folia:
            check(re.search(r"riptide\"?: 5", data(c.name, "Inventory")) is not None, "the trident still has Riptide V")
        s.send(f"gamemode creative {c.name}")   # it would stay a few minutes for someone it fights
        time.sleep(2)
        mark = c.mark()
        s.run("faf state set balance", r"World state: Blight -> Balance")
        deadline = time.monotonic() + 60
        while c.waitFor("system_chat", b"Starved", 1, mark) is None and time.monotonic() < deadline:
            time.sleep(1)
        time.sleep(1)
        gone = c.waitFor("system_chat", b"Starved", 1, mark) is not None
        if not folia:   # those called by an admin cannot be removed there
            gone = gone and any(", 0 champion" in l for l in s.run("faf debug hardship", r"Playing")[1])
        check(gone, "a champion leaves with its Blight")
        # Without the player, the trident and the farewell above are missing too: this says so.
        why = "" if c.error is None else next((l for l in reversed(s.lines) if "lost connection" in l), "the server gave no reason")
        check(c.error is None, f"the player stayed connected after the restart ({c.error}) {why}")
    finally:
        if c:
            c.close()
        s.stop()
    sent = {}
    for w in webhooks:
        sent.setdefault(w["event"], w)
    wanted = {"faf_champion_warning", "faf_champion_appeared", "faf_surge_started", "faf_surge_ended"}
    if not folia:
        wanted |= {"faf_champion_defeated", "faf_bounty_completed"}
    check(wanted <= set(sent), f"webhooks were sent for everything {sorted(wanted - set(sent))}")
    # The champion that was rolled first may have been announced as well.
    gale = next((w for w in webhooks if w["event"] == "faf_champion_warning" and w["champion"]["id"] == "barren_gale"), {})
    check(gale.get("champion") == {"id": "barren_gale", "name": "The Barren Gale", "color": "yellow"} and 0 < gale.get("seconds_left", 0) <= 4,
          f"the warning says who comes, and when ({gale.get('champion')}, {gale.get('seconds_left')} s)")
    if not folia:
        down = sent.get("faf_champion_defeated", {})
        check(down.get("players") == ["FafTester"] and down.get("weapon") == "Windfall", f"the defeat names the players and the weapon ({down.get('players')}, {down.get('weapon')})")
    console = (work / "console.log").read_text(encoding="utf-8").splitlines()
    errors = [l for l in console if re.search(r"Exception|/ERROR\]|ERROR\]", l) and "WEBHOOK" not in l.upper()
              and not re.search(r"minecraftservices|authlib|yggdrasil|Yggdrasil", l)]   # CI may not reach Mojang
    check(not errors, f"no errors in the console {errors[:4]}")
    print(f"\n{'ALL PASSED' if not bt.FAILURES else str(len(bt.FAILURES)) + ' FAILED'} ({a.loader} {a.minecraft})", flush=True)
    return 1 if bt.FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
