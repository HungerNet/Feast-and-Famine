"""Boot a real Fabric dedicated server with the Feast and Famine jar and check it end to end.

Modelled on HungerBridge's ci/boot_test.py. Boot 1: fresh start, mixins applied (FoodData is
force-loaded by a helper mod), console commands, graph enforcement, webhook delivered to the
HungerNet Bot's real webhook app, gameplay hooks (26.x), reload good/bad, live rolls on real
ticks. Boot 2: restart resumes the exact persisted state and roll index.

    python ci/boot_test.py --minecraft 26.3 --functional --jar <faf jar> \
        --helper ci/boottest-mod/faf-boottest.jar --java <jdk25>/bin/java --workdir boot-server \
        --templates autogen/FeastAndFamine --generated docs/generated_config.example.json \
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

USER_AGENT = "faf-local-boot-test/1.0"
ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
FORMAT = re.compile(r"§.")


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


def food(server, workdir, label, expect_level, expect_exhaustion):
    mark = server.mark()
    (workdir / "faf-boottest-trigger").write_text(label)
    line = server.waitFor(rf"\[FAF-BOOTTEST\] FOOD {label} ", 10, mark)
    found = re.search(r"nutrition\(10\+4\)=(\d+) exhaustion\(1\.0\)=([\d.]+)", line)
    check(found and int(found.group(1)) == expect_level and abs(float(found.group(2)) - expect_exhaustion) < 1e-4,
          f"FoodData hooks in {label}: {line.split('] ', 1)[-1]} (want {expect_level}, {expect_exhaustion})")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--minecraft", required=True)
    p.add_argument("--jar", type=Path, required=True)
    p.add_argument("--helper", type=Path, required=True)
    p.add_argument("--java", required=True)
    p.add_argument("--workdir", type=Path, required=True)
    p.add_argument("--templates", type=Path, required=True, help="directory containing split config templates")
    p.add_argument("--generated", type=Path, required=True, help="docs/generated_config.example.json")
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
    cfg.mkdir(parents=True)
    generated = json.loads(a.generated.read_text(encoding="utf-8"))
    generated["scheduler"]["roll_interval_seconds"] = 3600
    (cfg / "generated_config.json").write_text(json.dumps(generated, indent=2), encoding="utf-8")
    for name in ("settings.yaml", "states.yaml", "webhooks.yaml"):
        shutil.copy(a.templates / name, cfg / name)
    webhook_path = cfg / "webhooks.yaml"
    webhook_template = webhook_path.read_text(encoding="utf-8")
    webhook_on = webhook_template.replace("enabled: false", "enabled: true", 1) \
        .replace('"http://127.0.0.1:8000/webhook"', '"http://127.0.0.1:18765/webhook"', 1) \
        .replace('token: "CHANGE_ME"', 'token: "cross-secret"', 1)
    check("webhooks:\n  enabled: true" in webhook_on, "webhooks.yaml prepared with webhooks on")
    webhook_path.write_text(webhook_on, encoding="utf-8")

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
        s.waitFor(r"\[FeastAndFamine\] (No saved state|Resumed)", 30)   # the engine starts on the first tick
        boot = "\n".join(s.lines)
        check("No saved state; starting in Balance" in boot, "fresh start in the generated initial state (Balance)")
        check("[FAF-BOOTTEST] FoodData loaded with mixins" in boot, "FoodData class loads with FoodDataMixin applied")
        mixin_errors = [l for l in s.lines if re.search(r"(?i)mixin.*(error|fail)|InvalidInjection|feastandfamine.*Exception", l)]
        check(not mixin_errors, f"no mixin/injection errors during boot {mixin_errors[:3]}")

        line, out = s.run("faf state", r"Balance")
        check(True, "`/faf state` answers on the console: " + line.split(": ", 1)[-1])
        if a.functional:
            food(s, work, "balance", 14, 1.0)

        line, out = s.run("faf state set plenty", r"World state: Balance -> Plenty \(command by")
        check(True, "`/faf state set plenty`: " + line.split(": ", 1)[-1])
        if a.functional:
            time.sleep(0.5)
            food(s, work, "plenty", 15, 0.8)

        line, out = s.run("faf state set famine_2", r"(?i)not changed|cannot|not allowed|illegal")
        changed = any("World state:" in l for l in out)
        check(not changed, "Plenty -> Famine II is refused (graph enforced): " + line.split(": ", 1)[-1])

        s.run("faf state set balance", r"World state: Plenty -> Balance")
        line, _ = s.run("faf state advance", r"World state: Balance -> Famine I")
        check(True, "`/faf state advance` escalates Balance -> Famine I")
        if a.functional:
            time.sleep(0.5)
            food(s, work, "famine_1", round(4 * 0.9) + 10, 1.2)

        _, out = s.run("faf info", r"(?i)Feast & Famine|Famine I")
        check(any("Famine I" in l for l in out), "`/faf info` shows the current state")
        _, out = s.run("faf debug", r"(?i)Rolls in state|Last roll")
        check(True, "`/faf debug` prints scheduler details")
        line, _ = s.run("faf debug webhook", r"(?i)webhook", 20)
        check(True, "`/faf debug webhook`: " + line.split(": ", 1)[-1])

        # Bad reload keeps the previous config
        good_yaml = (cfg / "settings.yaml").read_text(encoding="utf-8")
        (cfg / "settings.yaml").write_text(good_yaml.replace("apply-interval-seconds: 5", "apply-interval-seconds: banana", 1),
                                         encoding="utf-8")
        line, _ = s.run("faf reload", r"Reload failed; keeping the previous configuration")
        check(True, "invalid settings.yaml is rejected on reload and the previous one kept")
        (cfg / "settings.yaml").write_text(good_yaml, encoding="utf-8")

        # Live rolls on real server ticks: 2 s interval
        generated["scheduler"]["roll_interval_seconds"] = 2
        (cfg / "generated_config.json").write_text(json.dumps(generated, indent=2), encoding="utf-8")
        s.run("faf reload", r"Configuration reloaded")
        check(True, "valid reload applies the new roll interval")
        time.sleep(13)
        _, out = s.run("faf debug", r"Rolls in state|Last roll")
        rolls = [l for l in out if "Roll" in l or "roll" in l]
        print("   debug:", " | ".join(r.split(": ", 1)[-1] for r in rolls), flush=True)
    finally:
        s.stop()
    check(s.process.returncode == 0, f"server 1 stopped cleanly (exit {s.process.returncode})")

    state_file = next(work.glob("**/feastandfamine/state.json"))
    saved = json.loads(state_file.read_text(encoding="utf-8"))
    print("   state.json:", {k: saved.get(k) for k in ("state", "roll_index", "rolls_in_state", "ticks_since_last_roll",
                                                       "total_active_ticks")}, flush=True)
    check(saved["roll_index"] >= 4, f"rolls happened on real ticks (rollIndex {saved['roll_index']} after ~13 s at 2 s)")

    if receiver:
        try:
            out, _ = receiver.communicate(timeout=10)
        except subprocess.TimeoutExpired:
            receiver.kill()
            out, _ = receiver.communicate()
        print("   receiver:\n      " + "\n      ".join(out.strip().splitlines()), flush=True)
        check("EMBED_TITLE" in out and "Plenty" in out, "HungerNet Bot built the Discord embed from the in-game webhook")

    # ---------------- boot 2 ----------------
    s = Server(work, a.java, props)
    try:
        s.waitFor(r"Done \(", 600)
        s.waitFor(r"\[FeastAndFamine\] (No saved state|Resumed)", 30)
        boot = "\n".join(s.lines)
        resumed = re.search(r"Resumed (.+?) \(roll (\d+), (\d+) ticks", boot)
        names = {"plenty": "Plenty", "balance": "Balance", "famine_1": "Famine I", "famine_2": "Famine II",
                 "famine_3": "Famine III", "blight": "Blight"}
        want = names.get(str(saved["state"]).lower(), str(saved["state"]))
        check(bool(resumed) and resumed.group(1) == want and int(resumed.group(2)) == saved["roll_index"]
              and int(resumed.group(3)) == saved["ticks_since_last_roll"],
              f"restart resumes the exact state: {resumed.group(0) if resumed else 'no Resumed line'} "
              f"(saved {want}, roll {saved['roll_index']}, {saved['ticks_since_last_roll']} ticks)")
    finally:
        s.stop()
    check(s.process.returncode == 0, f"server 2 stopped cleanly (exit {s.process.returncode})")
    errors = [l for l in (work / "console.log").read_text(encoding="utf-8").splitlines()
              if "FeastAndFamine" in l and ("ERROR" in l or "Exception" in l)
              and "Webhook " not in l]   # the one-shot receiver has exited; later deliveries fail by design
    check(not errors, f"no Feast and Famine errors in the console {errors[:3]}")
    print(f"\n{'ALL PASSED' if not FAILURES else str(len(FAILURES)) + ' FAILED'} ({a.minecraft})", flush=True)
    return 1 if FAILURES else 0


if __name__ == "__main__":
    sys.exit(main())
