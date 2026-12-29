#!/usr/bin/env python3
"""Launch a disposable Paper server and two local, offline Minecraft clients."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import tempfile
import time
import uuid
from xml.etree import ElementTree
import zipfile

TOOLS = Path(__file__).resolve().parent
PLAYER = "LinkedTester"
BACKUP = "DDDD-EEEE-FF"  # Test fixture only. Never read a real player's codes.


def packaged_plugin():
    # Match the Maven finalName even when an older JAR is still in target/.
    project = ElementTree.parse(TOOLS.parent / "pom.xml")
    name = project.findtext("{*}name")
    version = project.findtext("{*}version")
    return TOOLS.parent / "target" / f"{name}-{version}.jar"


def prepare(root, cache, plugin, port, version):
    # Reuse only runtime dependencies from an EULA-accepted test installation.
    for name in ("cache", "libraries", "versions"):
        if (cache / name).is_dir():
            shutil.copytree(cache / name, root / name)
    shutil.copyfile(cache / "eula.txt", root / "eula.txt")
    level = "flat" if version in ("1.8.8", "1.12.2", "1.16.5") else "minecraft:flat"
    (root / "server.properties").write_text(f"""server-ip=127.0.0.1
server-port={port}
online-mode=false
enforce-secure-profile=false
level-type={level}
generate-structures=false
view-distance=3
simulation-distance=3
spawn-protection=0
difficulty=peaceful
allow-nether=false
""")
    data = root / "plugins" / "Discord2FA"
    data.mkdir(parents=True)
    metrics = root / "plugins" / "bStats"
    metrics.mkdir()
    (metrics / "config.yml").write_text("enabled: false\n")
    jar = data.parent / "Discord2FA.jar"
    shutil.copyfile(plugin, jar)
    with zipfile.ZipFile(jar) as archive:
        config = archive.read("config.yml").decode("utf-8")
    if not re.search(r"^bot-token: Your token here\.$", config, re.M):
        raise ValueError("Use an unconfigured Discord2FA build for this test")
    config = re.sub(r"^(check-for-updates|metrics): .*", r"\1: false", config, flags=re.M)
    (data / "config.yml").write_text(config, encoding="utf-8")
    # CraftBukkit uses a name-based UUID for offline players.
    player = uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + PLAYER).encode()).digest(), version=3)
    salt = os.urandom(16).hex()
    digest = hashlib.sha256((salt + ":" + BACKUP.replace("-", "")).encode()).hexdigest()
    (data / "data.yml").write_text(f"""meta:
  version: 4
  salt: '{salt}'
  records: 1
players:
  {player}:
    name: {PLAYER}
    discord: '123456789012345678'
    backup:
      - '{digest}'
""")


def play(root, port, version, server):
    command = ["node", str(TOOLS / "paper" / "players.cjs"), str(port), version, PLAYER, BACKUP]
    marker = root / "resume-physics"
    with subprocess.Popen(command, cwd=root) as clients:
        try:
            deadline = time.monotonic() + 95
            while clients.poll() is None:
                if time.monotonic() >= deadline:
                    raise subprocess.TimeoutExpired(command, 95)
                if marker.exists():
                    marker.unlink()
                    # After the seat disappears, some clients need a position update
                    # to resume physics. Keep the player at the same coordinates.
                    server.stdin.write(f"minecraft:tp {PLAYER} {PLAYER}\n".encode())
                    server.stdin.flush()
                time.sleep(0.1)
            if clients.returncode:
                raise SystemExit(clients.returncode)
        finally:
            if clients.poll() is None:
                clients.kill()


def run(root, args):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        prepare(root, args.cache, args.plugin, port, args.version)
    log = root / "console.log"
    command = [args.java, "-Xmx1G", "-Dterminal.ansi=false", "-Dterminal.jline=false",
               "-jar", str(args.paper.resolve()), "nogui"]
    with log.open("w") as output, subprocess.Popen(
            command, cwd=root, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT) as server:
        try:
            deadline = time.monotonic() + 180
            while time.monotonic() < deadline:
                text = log.read_text(errors="replace")
                if server.poll() is not None:
                    break
                if "Done (" in text:
                    started = re.search(r"Starting minecraft server version (\S+)", text)
                    if not started or started.group(1) != args.version:
                        actual = started.group(1) if started else "unknown"
                        raise RuntimeError(f"Expected Minecraft {args.version}, got {actual}")
                    enabled = re.search(r"\[Discord2FA\] Discord2FA (\S+) enabled: storage YAML, "
                                        r".*bot not configured\.", text)
                    if not enabled:
                        break
                    if args.startup_only:
                        print(f"PASS  Paper {args.version} started with Discord2FA {enabled.group(1)} "
                              "(YAML, bot offline). No player sessions tested.", flush=True)
                        return
                    print(f"Paper {args.version} ready on loopback. Testing player actions.", flush=True)
                    play(root, port, args.version, server)
                    return
                time.sleep(0.5)
            raise RuntimeError("Paper or Discord2FA failed to start. Check the Java version and Paper cache.\n"
                               + "\n".join(log.read_text(errors="replace").splitlines()[-15:]))
        finally:
            if server.poll() is None:
                try:
                    server.communicate(input=b"stop\n", timeout=30)
                except subprocess.TimeoutExpired:
                    server.kill()


def terminate(signum, frame):
    raise SystemExit(128 + signum)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", help="Minecraft version, for example 1.21.11")
    parser.add_argument("paper", type=Path, help="Paper server JAR for the specified version")
    parser.add_argument("cache", type=Path, help="Initialized Paper test directory with eula.txt")
    parser.add_argument("--java", default="java", help="Server Java executable")
    parser.add_argument("--plugin", type=Path, help="Plugin JAR (defaults to the build named in pom.xml)")
    parser.add_argument("--startup-only", action="store_true",
                        help="Check server and plugin startup without Node.js or player sessions")
    args = parser.parse_args()
    if args.plugin is None:
        args.plugin = packaged_plugin()
    if not args.paper.is_file() or not args.plugin.is_file():
        parser.error("Supply a Paper JAR and build the plugin with mvn clean package first")
    eula = args.cache / "eula.txt"
    if not eula.is_file() or not re.search(r"^eula=true\s*$", eula.read_text(), re.M):
        parser.error("Point cache at an initialized test server where you have accepted the Minecraft EULA")
    args.java = shutil.which(args.java)
    if not args.java:
        parser.error("Install Java for your server or specify --java /path/to/java")
    args.java = str(Path(args.java).absolute())
    if not args.startup_only:
        if not shutil.which("node"):
            parser.error("Install Node.js 22 or newer")
        probe = subprocess.run(["node", "-p", "JSON.stringify(require('mineflayer').testedVersions)"],
                               cwd=TOOLS / "paper", stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        if probe.returncode:
            parser.error("Use Node.js 22+ and run npm ci --prefix tools/paper --ignore-scripts first")
        if args.version not in json.loads(probe.stdout):
            parser.error(f"Mineflayer has no tested client for {args.version}. "
                         "Use --startup-only to check the server without players.")
    signal.signal(signal.SIGTERM, terminate)
    with tempfile.TemporaryDirectory(prefix="discord2fa-paper-") as tmp:
        run(Path(tmp), args)
