"""Boot a real Fabric dedicated server with the Feast and Famine jar and check it end to end.

Modelled on HungerBridge's ci/boot_test.py.

Boot 1: fresh start in Balance, tier_1; mixins applied (FoodData is force-loaded by a helper
mod); the /faf command set (state query/set with tiers, next query/set/roll/clear, settings,
info, debug, reload); honest transition warnings (warning first, change after the delay);
webhooks delivered to HungerNet Bot's real webhook app (optional); gameplay hooks (26.x); a bad
reload is refused; live evaluations on real ticks.

Boot 2: the restart resumes the exact persisted state, its memory (evaluations held) and its age (so tier).

    python ci/boot_test.py --minecraft 26.3 --functional --jar <faf jar> \\
        --helper ci/boottest-mod/faf-boottest.jar --java <jdk25>/bin/java --workdir boot-server \\
        --config autogen/FeastAndFamine \\
        [--receiver-python <python with HungerNet Bot installed> --receiver ci/bot_receiver.py]

For 1.21.x: a JDK 21, --fooddata net.minecraft.class_1702 and no --functional (obfuscated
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
from pathlib import Path

USER_AGENT = "faf-local-boot-test/2.0"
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


def fabricServerUrl(mc):
    loader = next(v["loader"]["version"] for v in getJson(f"https://meta.fabricmc.net/v2/versions/loader/{mc}")
                  if v["loader"].get("stable", True))
    installer = next(v["version"] for v in getJson("https://meta.fabricmc.net/v2/versions/installer") if v.get("stable"))
    return f"https://meta.fabricmc.net/v2/versions/loader/{mc}/{loader}/{installer}/server/jar", loader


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


def prepare(cfg: Path, template: Path):
    """Copies the shipped folder and points its webhook at the local receiver; a short warning delay."""
    shutil.copytree(template, cfg)
    webhooks = cfg / "webhooks.yaml"
    text = webhooks.read_text(encoding="utf-8")
    on = text.replace("enabled: false", "enabled: true", 1) \
        .replace('"http://127.0.0.1:8000/webhook"', '"http://127.0.0.1:18765/webhook"', 1) \
        .replace('token: "CHANGE_ME"', 'token: "cross-secret"', 1)
    check(on != text and "enabled: true" in on, "webhooks.yaml prepared with the local receiver")
    webhooks.write_text(on, encoding="utf-8")
    settings = cfg / "settings.yaml"
    s = settings.read_text(encoding="utf-8")
    quick = re.sub(r"(?m)^  delay: .*$", "  delay: 3s", s, count=1)
    check(quick != s, "settings.yaml prepared with a 3s transition warning")
    settings.write_text(quick, encoding="utf-8")


def quickBalancing(cfg: Path, originals: dict):
    """Every state reconsiders each second (balancing.yaml; chances and splits unchanged)."""
    f = cfg / "balancing.yaml"
    originals[f] = f.read_text(encoding="utf-8")
    text, count = re.subn(r"(?m)^(\s+)evaluation: .*$", r"\1evaluation: 1s", originals[f])
    check(count == len(STATES), f"balancing.yaml prepared with 1s evaluations ({count} states)")
    f.write_text(text, encoding="utf-8")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--minecraft", required=True)
    p.add_argument("--jar", type=Path, required=True)
    p.add_argument("--helper", type=Path, required=True)
    p.add_argument("--java", required=True)
    p.add_argument("--workdir", type=Path, required=True)
    p.add_argument("--config", type=Path, default=Path("autogen/FeastAndFamine"), help="the shipped config folder")
    p.add_argument("--receiver-python")
    p.add_argument("--receiver", type=Path)
    p.add_argument("--fooddata", default="net.minecraft.world.food.FoodData")
    p.add_argument("--functional", action="store_true", help="FoodData has Mojang names at runtime (26.x)")
    a = p.parse_args()

    work = a.workdir.resolve()
    if work.exists():
        shutil.rmtree(work)
    (work / "mods").mkdir(parents=True)
    url, loader = fabricServerUrl(a.minecraft)
    print(f"Fabric server {a.minecraft} loader {loader}", flush=True)
    download(url, work / "server.jar")
    (work / "eula.txt").write_text("eula=true\n")
    (work / "server.properties").write_text("server-ip=127.0.0.1\nserver-port=25599\nonline-mode=false\n"
                                            "view-distance=4\nsimulation-distance=4\npause-when-empty-seconds=-1\n")
    shutil.copy(a.jar, work / "mods" / a.jar.name)
    shutil.copy(a.helper, work / "mods" / a.helper.name)

    cfg = work / "config" / "FeastAndFamine"
    cfg.parent.mkdir(parents=True)
    prepare(cfg, a.config)

    receiver = None
    if a.receiver_python:
        receiver = subprocess.Popen([a.receiver_python, str(a.receiver)], stdout=subprocess.PIPE,
                                    stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        print("receiver:", receiver.stdout.readline().strip(), flush=True)

    props = [f"-Dfaf.boottest.fooddata={a.fooddata}"] + (["-Dfaf.boottest.functional=true"] if a.functional else [])

    # ---------------- boot 1 ----------------
    s = Server(work, a.java, props)
    try:
        s.waitFor(r"Done \(", 900)
        s.waitFor(r"\[FeastAndFamine\] (No saved world|Resumed)", 30)   # the engine starts on the first tick
        boot = "\n".join(s.lines)
        check("No saved world; starting in Balance / Settled" in boot, "fresh start in Balance, tier_1 (Settled)")
        check("[FAF-BOOTTEST] FoodData loaded with mixins" in boot, "FoodData class loads with FoodDataMixin applied")
        mixin_errors = [l for l in s.lines if re.search(r"(?i)mixin.*(error|fail)|InvalidInjection|feastandfamine.*Exception", l)]
        check(not mixin_errors, f"no mixin/injection errors during boot {mixin_errors[:3]}")
        legacy = [l for l in s.lines if "is not a known setting" in l or "is missing" in l]
        check(not legacy, f"the shipped folder loads without warnings {legacy[:3]}")

        _, out = s.run("faf state query", r"Lasted")
        check(any("Balance" in l and "Settled" in l for l in out), "`/faf state query` shows state, tier and age")
        if a.functional:
            food(s, work, "balance", 14, 1.0)

        line, _ = s.run("faf state set plenty", r"World state: Balance -> Plenty \(admin-set by")
        check(True, "`/faf state set plenty`: " + tail(line))
        if a.functional:
            time.sleep(0.5)
            food(s, work, "plenty", 15, 0.8)

        line, _ = s.run("faf state set plenty tier_2", r"Plenty moved to Waning \(tier_2\)")
        check(True, "`/faf state set <state> <tier>` moves the tier (the bot posts it): " + tail(line))
        _, out = s.run("faf state query", r"Lasted")
        check(any("Plenty" in l and "Waning" in l for l in out), "the query shows the new tier")
        ages = re.search(r"tiers: \{ tier_2: ([^,]+), tier_3: ([^}]+?) \}",
                         (cfg / "balancing.yaml").read_text(encoding="utf-8").split("\nplenty:")[1].split("\n\n")[0])
        tier3 = re.sub(r"(\d+h) 0m", r"\1", ages.group(2)) if ages else "?"
        check(any(re.search(rf"Tier\W+tier_2, tier_3 at {re.escape(tier3)} of age", l) for l in out),
              f"the tier follows age: admin tier_2 makes Plenty as old as tier_2 ({ages.group(1) if ages else '?'}), "
              f"and tier_3 begins at {tier3} from balancing.yaml")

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
        s.run("faf reload", r"Configuration reloaded")
        check(True, "a valid reload applies the new evaluation timing")
        time.sleep(15)
        for f, text in originals.items():
            f.write_text(text, encoding="utf-8")
        s.run("faf reload", r"Configuration reloaded")
        time.sleep(4)   # let a change that was already announced finish
    finally:
        s.stop()
    check(s.process.returncode == 0, f"server 1 stopped cleanly (exit {s.process.returncode})")

    state_file = next(work.glob("**/feastandfamine/state.json"))
    saved = json.loads(state_file.read_text(encoding="utf-8"))
    print("   state.json:", {k: saved.get(k) for k in ("state", "evaluations_held", "evaluation_count",
                                                       "total_active_ticks", "pending")}, flush=True)
    check(saved["format"] == 3, "state.json is format 3")
    check("phase" not in saved and "tier" not in saved, "the tier is derived from the state's age, not stored")
    check(saved["evaluation_count"] >= 8, f"evaluations happened on real ticks ({saved['evaluation_count']} after ~15 s at 1 s)")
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
        s.waitFor(r"\[FeastAndFamine\] (No saved world|Resumed)", 30)
        boot = "\n".join(s.lines)
        resumed = re.search(r"Resumed (.+?)(?: / (.+?))? \(age", boot)
        want = NAMES.get(str(saved["state"]).lower(), str(saved["state"]))
        check(bool(resumed) and resumed.group(1) == want,
              f"restart resumes the exact state: {resumed.group(0) if resumed else 'no Resumed line'} (saved {want})")
        _, out = s.run("faf debug", r"Chance now")
        held = saved["evaluations_held"]
        check(any(re.search(rf"State\s+{re.escape(saved['state'])}\b.*\(held {held};", l) for l in out),
              f"restart resumes the state's memory (held {held})")
    finally:
        s.stop()
    check(s.process.returncode == 0, f"server 2 stopped cleanly (exit {s.process.returncode})")
    errors = [l for l in (work / "console.log").read_text(encoding="utf-8").splitlines()
              if "FeastAndFamine" in l and ("ERROR" in l or "Exception" in l)
              and "Webhook " not in l   # the one-shot receiver has exited; later deliveries fail by design
              and "Reload failed" not in l and "  settings.yaml" not in l]
    check(not errors, f"no Feast and Famine errors in the console {errors[:3]}")
    print(f"\n{'ALL PASSED' if not FAILURES else str(len(FAILURES)) + ' FAILED'} ({a.minecraft})", flush=True)
    return 1 if FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
