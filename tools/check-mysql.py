#!/usr/bin/env python3
"""Run the storage integration tests with an isolated MySQL 8+ server.

Usage: python3 tools/check-mysql.py /path/to/mysql-connector-j.jar
Requires mysqld, Maven and the JDK on PATH. No existing MySQL service is used.
"""

import argparse
import os
from pathlib import Path
import secrets
import shutil
import signal
import socket
import subprocess
import tempfile
import time


def terminate(signum, frame):
    # Run the cleanup blocks on cancellation by a CI runner or shell.
    raise SystemExit(128 + signum)


def wait_for_mysql(server, port, pid_file):
    for _ in range(300):
        if server.poll() is not None:
            raise RuntimeError("Test mysqld exited during startup")
        if pid_file.exists() and pid_file.read_text().strip() == str(server.pid):
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=1) as client:
                    if client.recv(1):
                        return
            except OSError:
                pass
        time.sleep(0.2)
    raise RuntimeError("Timed out waiting for test mysqld")


def run(tmp, connector):
    pid = tmp / "mysql.pid"
    log = tmp / "mysql.log"
    server_args = [
        "mysqld", "--no-defaults", "--datadir=" + str(tmp / "data"),
        "--socket=" + str(tmp / "mysql.sock"), "--pid-file=" + str(pid),
        "--tmpdir=" + str(tmp), "--log-error=" + str(log),
        "--bind-address=127.0.0.1", "--skip-name-resolve", "--mysqlx=OFF",
        "--skip-log-bin", "--secure-file-priv=NULL", "--innodb-buffer-pool-size=32M",
        "--performance-schema=OFF",
    ]
    password = secrets.token_hex(24)
    setup = tmp / "setup.sql"
    with setup.open("w") as sql:
        sql.write(f"CREATE USER 'd2fa_it'@'127.0.0.1' IDENTIFIED BY '{password}' REQUIRE SSL;\n")
        for database in ("d2fav3", "d2fav4", "d2fafresh", "d2farollback"):
            sql.write(f"CREATE DATABASE {database};\n")
            sql.write(f"GRANT ALL ON {database}.* TO 'd2fa_it'@'127.0.0.1';\n")

    try:
        subprocess.run(server_args + ["--initialize"], cwd=tmp, check=True, timeout=120)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        server_args.extend(["--port=" + str(port), "--init-file=" + str(setup)])
        with subprocess.Popen(server_args, cwd=tmp) as server:
            try:
                wait_for_mysql(server, port, pid)
                env = dict(os.environ, D2FA_IT_PORT=str(port), D2FA_IT_PASSWORD=password)
                result = subprocess.run(
                    ["mvn", "-B", "-ntp", f"-Dmaven.test.additionalClasspath={connector}",
                     "-Dtest=SqlStorageMySqlIT", "test"],
                    cwd=Path(__file__).resolve().parents[1], env=env)
                return result.returncode
            finally:
                server.terminate()
                try:
                    server.wait(timeout=30)
                except subprocess.TimeoutExpired:
                    server.kill()
    except (RuntimeError, subprocess.SubprocessError):
        if log.exists():
            for line in log.read_text(errors="replace").splitlines():
                if "[ERROR]" in line:
                    print(line.replace(password, "***"))
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("connector", type=Path, help="MySQL Connector/J JAR")
    args = parser.parse_args()
    if not args.connector.is_file():
        parser.error("Supply a MySQL Connector/J JAR")
    for command in ("mysqld", "mvn"):
        if not shutil.which(command):
            parser.error(f"{command} must be available on PATH")
    signal.signal(signal.SIGTERM, terminate)
    with tempfile.TemporaryDirectory(prefix="d2fa-mysql-", dir="/tmp") as directory:
        raise SystemExit(run(Path(directory), args.connector.resolve()))
