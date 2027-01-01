"""Hardship on a real server with a real player: the Scourge of a Blight (set, query, roll, warning,
arrival at the world spawn, color, totem, loot), midnight, Blighted Creatures, surges, golden
apples, unique weapons (in an anvil, at an enchanting table, thrown in a thunderstorm, and what creepers
think of them), a Scourge that exists only as a file, and a restart in the middle of a fight.

    python ci/hardship_test.py --loader paper --minecraft 26.4.1 --jar <faf jar> \\
        --java <jdk25>/bin/java --workdir hardship-server --config autogen/FeastAndFamine

Chances and waits are shortened in a copy of the shipped configuration. Folia has no /data, /team and
/damage, so there only what the mod and the client report is checked. Exit code 0 = pass.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import struct
import sys
import threading
import time
import uuid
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
arrival: { chat: "{scourge} is here" }
"""


def edit(path: Path, *changes):
    text = path.read_text(encoding="utf-8")
    for pattern, new in changes:
        text, n = re.subn(pattern, new, text, count=1, flags=re.M)
        if n != 1:
            raise SystemExit(f"{path.name}: nothing matches {pattern!r}")
    path.write_text(text, encoding="utf-8")


def configure(cfg: Path):
    # As 1.0-dev.12 had it. The mod brings it up to date when it starts, and everything below needs that.
    for p in (cfg / "advanced").iterdir():
        p.rename(cfg / p.name)
    (cfg / "advanced").rmdir()
    (cfg / "settings.yaml").write_text(SETTINGS, encoding="utf-8")
    edit(cfg / "hardship.yaml",
         (r"^  chance: 75%", "  chance: 0%"),   # the test decides
         (r"^  warning: 2m", "  warning: 4s"),
         (r"^  kills: 12 ", "  kills: 3  "),
         (r"^  transition: 20s", "  transition: 4s"),
         (r"^  blight: \{.*\}", "  blight: { blighted: 100%, illusioners: 0% }"),
         (r"^  chance-per-minute: 6%", "  chance-per-minute: 0%"))
    edit(cfg / "scourges" / "barren_gale.yaml", (r"^weapon-chance: 50%", "weapon-chance: 100%"))
    edit(cfg / "blighted.yaml", (r"^  chance: 12%", "  chance: 100%"))
    edit(cfg / "loot.yaml", (r"^(\s*)chance: 10%", r"\1chance: 100%"))
    (cfg / "scourges" / "file_only.yaml").write_text(NEW_CHAMPION, encoding="utf-8")
    (cfg / "scourges").rename(cfg / "champions")
    for f in [cfg / n for n in ("settings.yaml", "hardship.yaml", "loot.yaml", "bounties.yaml")] + sorted((cfg / "champions").iterdir()):
        old = f.read_text(encoding="utf-8").replace("faf_scourge_", "faf_champion_").replace("{scourge}", "{champion}").replace("scourge-loot:", "champion-loot:")
        old = re.sub(r"(?m)^( *)scourge:", r"\1champion:", re.sub(r"kill_(different_)?scourges", r"kill_\1champions", old))
        f.write_text(old, encoding="utf-8")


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


def weapons(s, c, data, minecraft):
    """What the unique weapons do, on a glass platform (nothing spawns on it) in the sky."""
    s.run("faf state set balance", r"World state: Plenty -> Balance")
    s.send("weather clear")
    home = " ".join(re.findall(r"(-?[\d.]+)d", data(c.name, "Pos")))
    s.send(f"tp {c.name} 0.5 201 0.5")
    time.sleep(3)
    s.send(f"clear {c.name}")   # not sooner: saplings lie around where the leaves were
    for command in ("fill -40 200 -10 40 200 10 minecraft:glass", "setblock 0 201 2 minecraft:anvil", "setblock 2 201 0 minecraft:enchanting_table"):
        s.run(command, r"filled|Changed the block")
    s.send(f"xp add {c.name} 200 levels")

    def give(weapon):
        s.run(f"faf scourge weapon {weapon} {c.name}", r"receives")

    def bag():
        return data(c.name, "Inventory")

    def anvil():
        """Puts the first two items of the hotbar into the anvil and takes what comes out."""
        window = c.openBlock(0, 201, 2)
        check(window is not None, "the anvil opens")
        for slot in (30, 31, 2):
            c.shiftClick(window or 0, slot)
        c.closeWindow(window or 0)
        time.sleep(0.5)
        return bag()

    # --- anvils
    give("shatterglass"), give("shatterglass")
    inv = anvil()
    check(re.search(r"multishot\"?: 4", inv) is not None and inv.count("weapon:shatterglass") == 1, f"two Shatterglasses make one with Multishot IV: {inv[:300]}")
    s.send(f"clear {c.name}")
    s.run(f"give {c.name} minecraft:enchanted_book[stored_enchantments={{{'levels:{' if minecraft == '1.21.1' else ''}\"minecraft:mending\":1{'}' if minecraft == '1.21.1' else ''}}}]", r"Gave")
    give("voidrender")
    window = c.openBlock(0, 201, 2)
    for slot in (31, 30, 2):
        c.shiftClick(window or 0, slot)
    c.closeWindow(window or 0)
    time.sleep(0.5)
    inv = bag()
    check("weapon:voidrender" in inv and "enchanted_book" in inv and inv.count("mending") == 1, "Voidrender takes no Mending")

    # --- enchanting tables: a plain sword, and one that is marked as a locked weapon
    def offers(marker):
        s.send(f"clear {c.name}")
        s.run(f"give {c.name} minecraft:netherite_sword{marker}", r"Gave")
        window, mark = c.openBlock(2, 201, 0), c.mark()
        c.shiftClick(window or 0, 29)
        time.sleep(0.5)
        costs = [int.from_bytes(p[-2:], "big") for _, p in c.since(mark, "container_set_data") if int.from_bytes(p[-4:-2], "big") < 3]
        c.closeWindow(window or 0)
        return any(costs)
    check(offers(""), "an enchanting table has offers for a plain sword")
    check(not offers('[custom_data={PublicBukkitValues:{"feastandfamine:item":"weapon:voidrender"}}]'), "and none for a locked weapon")

    # --- creepers
    def comes():
        s.send("summon minecraft:creeper 25.5 201 0.5 {Fuse:200,PersistenceRequired:1b}")
        closer = False
        for _ in range(16):
            time.sleep(0.5)
            if any("passed" in l for l in s.run("execute positioned 0.5 201 0.5 if entity @e[type=minecraft:creeper,distance=..12]", r"Test passed|Test failed", 10)[1]):
                closer = True
                break
        s.send("kill @e[type=minecraft:creeper]")
        return closer
    s.send(f"clear {c.name}")
    s.send("setblock 2 201 0 minecraft:air")
    give("stormcaller")
    time.sleep(1)
    check(not comes(), "creepers do not care about Channeling II")
    give("stormcaller")
    inv = anvil()
    check(re.search(r"channeling\"?: 3", inv) is not None and "loyalty" in inv, "two Stormcallers make one with Channeling III")
    # What is taken out of an anvil goes to the last slot of the hotbar; the first one is in the hand.
    s.run(f"item replace entity {c.name} hotbar.0 from entity {c.name} hotbar.8", r"Replaced")
    s.send(f"item replace entity {c.name} hotbar.8 with minecraft:air")
    time.sleep(1)
    check(comes(), "creepers notice whoever holds Channeling III from afar")

    # --- lightning: on a husk, and from there to another and past a villager
    s.send("weather thunder")
    s.send("setblock 0 201 2 minecraft:air")
    s.send(f"tp {c.name} -30.5 201 0.5")
    time.sleep(8)
    owner = struct.unpack(">4i", uuid.UUID(bytes=hashlib.md5(f"OfflinePlayer:{c.name}".encode()).digest(), version=3).bytes)

    def health(tag):
        m = re.search(r"([\d.]+)f", data(f"@e[tag={tag},limit=1]", "Health"))
        return float(m.group(1)) if m else 0
    # A bolt of the storm itself burns, and now and then hits the platform: only what burns twice is Stormcaller's.
    for again in (True, False):
        for x, z, who in ((0.5, 0.5, "husk"), (7.5, 0.5, "husk"), (9, 0.5, "villager"), (14.5, 0.5, "creeper")):
            s.run(f"summon minecraft:{who} {x} 201 {z} {{NoAI:1b,Tags:[\"x{int(x)}\"]}}", r"Summoned")
        s.run(f"summon minecraft:trident 0.5 206 0.5 {{NoGravity:1b,Owner:[I;{','.join(map(str, owner))}]}}", r"Summoned")
        s.run(f"data modify entity @e[type=minecraft:trident,limit=1] item set from entity {c.name} Inventory[0]", r"Modified")
        # Paper 1.21.11 takes a trident's damage from its data, where the command leaves 2.
        s.run("data merge entity @e[type=minecraft:trident,limit=1] {damage:8.0d,NoGravity:0b,Motion:[0.0,-1.0,0.0]}", r"Modified")
        time.sleep(2.5)
        first, second, villager, third = (health(t) for t in ("x0", "x7", "x9", "x14"))
        powered = "powered: 1b" in data("@e[tag=x14,limit=1]")
        fire = [data(f"@e[tag={t},limit=1]", "Fire") for t in ("x0", "x7", "x14")]
        calm = all(re.match(r"-?\d+s?", f) and int(f.split("s")[0]) <= 0 for f in fire)
        _, flames = s.run("execute if blocks -8 201 -8 24 203 8 -8 205 -8 all", r"Test passed|Test failed", 10)
        clean = any("passed" in l for l in flames)
        if calm and clean or not again:
            break
        print(f"something burns ({fire}, flames: {not clean}); once more, in case it was the storm")
        s.send("kill @e[type=!minecraft:player]")
        s.send("fill -8 201 -8 24 203 8 minecraft:air")
        time.sleep(1)
    s.send("weather clear")
    check(4 <= first <= 11, f"the trident and its lightning both hurt whom it hits ({first})")
    check(14 <= second < 20 and 14 <= third < 20, f"in a thunderstorm it goes on, from one to the next ({second}, {third})")
    check(villager == 20, f"but not to villagers ({villager})")
    check(powered, "and it charges creepers")
    check(calm, f"nobody burns ({fire})")
    check(clean, "and nothing does")
    s.send("kill @e[type=!minecraft:player]")
    s.send("weather clear")
    s.send(f"clear {c.name}")
    give("tidebreaker")   # looked for again after the restart
    # Back down: the next Scourge must neither come to the platform nor be too far away for its boss bar.
    s.send(f"tp {c.name} {home}")
    s.run("fill -40 200 -10 40 200 10 minecraft:air", r"filled")
    time.sleep(1)
    s.run("faf state set plenty", r"World state: Balance -> Plenty")


def illusioners(s, c, folia):
    """The Mirage and an ordinary Illusioner fight a player. Neither may turn invisible: the game would draw images of it, in walls too."""
    s.run(f"faf scourge spawn mirage {c.name}", r"Calling")
    if folia:   # nothing there can look at a mob
        time.sleep(5)
        return
    s.run(f"execute at {c.name} run summon minecraft:illusioner ~5 ~1 ~ {{Tags:[\"plain\"],PersistenceRequired:1b}}", r"Summoned")
    # It stands in the Mirage's line of fire, and would sometimes be shot before the end.
    s.run("effect give @e[tag=plain] minecraft:resistance 1000 4 true", r"Applied ")
    test = lambda selector: any("passed" in l for l in s.run(f"execute if entity @e[type=minecraft:illusioner,{selector}]", r"Test passed|Test failed", 10)[1])
    mirage = "tag=faf.champion.mirage"
    seen, dark, copies = 0, 0, False
    for _ in range(12):   # Minecraft's own spell takes a second, lasts a minute and is the first thing one does
        time.sleep(0.5)
        seen += test('nbt={active_effects:[{id:"minecraft:invisibility"}]}')
        dark += test(mirage) and not test(mirage + ",nbt={Glowing:1b}")
        copies = copies or test("tag=faf.decoy")
    check(test(mirage), "the Mirage is here")
    check(test("tag=plain"), "and so is an ordinary Illusioner")
    check(seen == 0, f"neither turns invisible ({seen} of 12 times)")
    check(dark == 0, f"the Mirage always glows ({dark} of 12 times not)")
    check(copies, "it makes copies from the start")
    s.send("kill @e[type=minecraft:illusioner]")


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
    # A file of its own up to 1.0-dev.14; it becomes a part of settings.yaml.
    (cfg / "webhooks.yaml").write_text("# Webhooks\n\nenabled: true\nserver-id: smp\nendpoints:\n"
                                       f'  - url: "http://127.0.0.1:{port}/webhook"\n    token: "test"\n    events: []\n', encoding="utf-8")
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
        _, out = s.run("faf scourge query", r"Blight|Called|will appear|is here|appeared|defeated", 10)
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

        # --- the Scourge of a Blight
        mark = c.mark()
        s.run("faf scourge set starved", r"there is none")
        check(True, "a Scourge can only be set during a Blight")
        blightMark = c.mark()
        s.run("faf state set blight", r"World state: Balance -> Blight")
        check(c.waitFor("system_chat", b"Bounties of this Blight", 10, blightMark) is not None, "a Blight has bounties of its own")
        check("no Scourge" in query(), "a Blight can come without a Scourge")
        s.run("faf scourge roll", r"will appear at the world spawn in")
        s.run("faf scourge set nobody", r"There is no Scourge nobody")
        line, _ = s.run("faf scourge set barren_gale", r"will appear at the world spawn in")
        check("Barren Gale" in line, "`/faf scourge set`: " + bt.tail(line))
        check("Barren Gale" in query(), "`/faf scourge query` names it")
        check(c.waitFor("set_title_text", b"Get ready", 10, mark) is not None, "players are told to get ready")
        check(not any("has appeared" in l for l in s.lines), "the warning comes before the Scourge")
        s.waitFor(r"The Scourge barren_gale has appeared at the world spawn", 40)
        check(c.waitFor("boss_event", b"Barren Gale", 10, mark) is not None, "its boss bar is shown")
        time.sleep(1)
        here = query()
        check("is here" in here, "`/faf scourge query` tells where it is: " + bt.tail(here)[-90:])
        s.run("faf scourge roll", r"is already here")
        check(True, "there is only one Scourge at a time")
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
        s.run(f"faf scourge weapon tidebreaker {c.name}", r"receives")
        time.sleep(1)
        if not folia:
            inv = data(c.name, "Inventory")
            check(re.search(r"riptide\"?: 5", inv) is not None and "weapon:tidebreaker" in inv, "`/faf scourge weapon` gives a trident with Riptide V")

        # --- midnight
        _, out = s.run("faf debug hardship", r"Playing")
        check(any("held at midnight" in l for l in out), "the sky is held at midnight")
        if not folia:
            t = daytime(s)
            check(t is not None and abs(t - 18000) <= 40, f"it is midnight ({t})")

        # --- Blighted Creatures
        def blighted():
            _, out = s.run("faf debug hardship", r"Playing")
            m = next((m for m in (re.search(r"(\d+) Blighted, \d+ Scourge", l) for l in out) if m), None)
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

            # --- the hunt for the next Scourge, and what the kills give
            check("3 more Blighted" in query(), "a defeated Scourge begins the hunt for the next: " + bt.tail(query())[-120:])
            check(c.waitFor("boss_event", b"The Hunt", 10, blightMark) is not None, "the hunt has a bar")
            mark = c.mark()
            food = lambda: int(re.search(r"(\d+)", data(c.name, "foodLevel") or "-1").group(1))
            killed, deadline = 0, time.monotonic() + 120
            while killed < 3 and time.monotonic() < deadline:
                hit = "@e[tag=faf.blighted,limit=1,sort=random]"
                _, out = s.run(f"damage {hit} 1000 minecraft:player_attack by {c.name}", r"Applied|No entity|nvulnerable")
                killed += any("Applied" in l for l in out)
                time.sleep(0.5)
            check(c.waitFor("set_action_bar_text", b"hunger lets go", 5, mark) is not None, "a Blighted Creature gives relief from the hunger")
            bread = '@e[type=item,nbt={Item:{id:"minecraft:bread"}},limit=1]'
            _, out = s.run(f"item replace entity {c.name} weapon.mainhand from entity {bread} contents", r"Replaced|No entity|no|Unknown|Incorrect", 10)
            check("food:special" in data(c.name, "SelectedItem"), "it carries Grave Bread: " + bt.tail(out[-1]))
            s.run(f"item replace entity {c.name} enderchest.0 from entity {c.name} weapon.mainhand", r"Replaced")   # for after the restart
            deadline = time.monotonic() + 40
            while "is here" not in query() and time.monotonic() < deadline:
                time.sleep(1)
            second = next((i for i in IDS if data(f"@e[tag=faf.champion.{i},tag=faf.order.2,limit=1]", "Health")), None)
            check(second not in (None, "barren_gale"), f"the kills draw out another Scourge ({second})")
            s.send("kill @e[tag=faf.order.2]")

        # --- surge
        mark = c.mark()
        s.run("faf surge start", r"The surge begins")
        check(c.waitFor("boss_event", b"Blight Surge", 5, mark) is not None, "a surge shows its boss bar")
        s.run("faf surge query", r"running for another")
        s.run("faf surge stop", r"The surge is over")
        check(True, "`/faf surge start|query|stop`")

        illusioners(s, c, folia)

        # --- every Scourge fights for a while, one of them known only from a file
        s.run("faf scourge spawn file_only", r"Calling The File")
        time.sleep(1)
        check("The File" in query(), "a new file in advanced/scourges/ is a new Scourge")
        for i in IDS:
            s.run(f"faf scourge spawn {i} {c.name}", r"Calling")
        time.sleep(30)
        called = query().count("Called by an admin")
        check(called >= 5, f"Scourges called by an admin are here ({called}; they may kill each other)")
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
            weapons(s, c, data, a.minecraft)
        mark = c.mark()
        c.command("faf bounties")
        check(c.waitFor("system_chat", b"Three", 5, mark) is not None or c.waitFor("system_chat", b"/", 1, mark) is not None, "a player can look at their bounties")

        # --- a restart in the middle of a Scourge's visit
        s.run("faf state set blight", r"World state: Plenty -> Blight")
        s.run("faf scourge set starved", r"will appear")
        s.waitFor(r"The Scourge starved has appeared", 40)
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
        check("Starved" in here and "is here" in here, "after a restart the same Scourge is still here: " + bt.tail(here)[-90:])
        s.run("faf scourge roll", r"is already here")
        check(c.waitFor("boss_event", b"Starved", 10) is not None, "its boss bar returns")
        if not folia:
            check(re.search(r"riptide\"?: 5", data(c.name, "Inventory")) is not None, "the trident still has Riptide V")
            # --- the special food, without what was left of the relief
            s.run(f"item replace entity {c.name} weapon.mainhand from entity {c.name} enderchest.0", r"Replaced")
            s.run(f"effect give {c.name} minecraft:hunger 2 200", r"Applied")
            time.sleep(3)
            before, mark = int(re.search(r"(\d+)", data(c.name, "foodLevel")).group(1)), c.mark()
            c.useItem()
            time.sleep(2.5)
            after = int(re.search(r"(\d+)", data(c.name, "foodLevel")).group(1))
            # 5 points, and 3 at most if the Blight halved it. One can be lost to hunger before the last bite.
            check(before <= 14 and before + 4 <= after <= before + 6, f"Grave Bread feeds as in Balance ({before} -> {after})")
            check(c.waitFor("set_action_bar_text", b"hunger lets go", 5, mark) is not None, "and gives relief")

        # --- one file back to its default
        loot, default = cfg / "loot.yaml", (a.config / "loot.yaml").read_text(encoding="utf-8")
        edited = loot.read_text(encoding="utf-8")
        s.run("faf config reset loot", r"loot.yaml has its default again")
        check(edited != default and loot.read_text(encoding="utf-8") == default, "`/faf config reset loot`")
        check((cfg / "storage/backups/reset/loot.yaml").read_text(encoding="utf-8") == edited, "the file as it was is kept")
        s.run("faf config reset advanced/scourges/barren_gale.yaml", r"barren_gale.yaml has its default again")
        s.run("faf config reset file_only", r"a Scourge of your own")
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
            gone = gone and any(", 0 Scourge" in l for l in s.run("faf debug hardship", r"Playing")[1])
        check(gone, "a Scourge leaves with its Blight")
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
    wanted = {"faf_scourge_warning", "faf_scourge_appeared", "faf_surge_started", "faf_surge_ended"}
    if not folia:
        wanted |= {"faf_scourge_defeated", "faf_bounty_completed"}
    check(wanted <= set(sent), f"webhooks were sent for everything {sorted(wanted - set(sent))}")
    # The Scourge that was rolled first may have been announced as well.
    gale = next((w for w in webhooks if w["event"] == "faf_scourge_warning" and w["scourge"]["id"] == "barren_gale"), {})
    check(gale.get("scourge") == {"id": "barren_gale", "name": "The Barren Gale", "color": "yellow"} and 0 < gale.get("seconds_left", 0) <= 4,
          f"the warning says who comes, and when ({gale.get('scourge')}, {gale.get('seconds_left')} s)")
    if not folia:
        down = sent.get("faf_scourge_defeated", {})
        check(down.get("players") == ["FafTester"] and down.get("weapon") == "Windfall", f"the defeat names the players and the weapon ({down.get('players')}, {down.get('weapon')})")
    console = (work / "console.log").read_text(encoding="utf-8").splitlines()
    errors = [l for l in console if re.search(r"Exception|/ERROR\]|ERROR\]", l) and "WEBHOOK" not in l.upper()
              and not re.search(r"minecraftservices|authlib|yggdrasil|Yggdrasil", l)]   # CI may not reach Mojang
    check(not errors, f"no errors in the console {errors[:4]}")
    print(f"\n{'ALL PASSED' if not bt.FAILURES else str(len(bt.FAILURES)) + ' FAILED'} ({a.loader} {a.minecraft})", flush=True)
    return 1 if bt.FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
