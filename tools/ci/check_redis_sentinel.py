"""Run a disposable failover drill with the gateway's packaged Spring Data Redis client."""
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
import zipfile

ROOT = Path(__file__).resolve().parents[2]
DATA = ("redis", "redis-b", "redis-c")
SENTINELS = ("sentinel-1", "sentinel-2", "sentinel-3")
CLIENTS = ("gateway", "user-service", "trade-service", "program-service",
           "admin-service", "agent-service", "notification-service", "pay-service")
PROJECT = "ticket-sentinel-it-" + secrets.token_hex(6)
PROBE = PROJECT + "-probe"
ENV = dict(os.environ, REDIS_PASSWORD=secrets.token_hex(24), DATA_KEY=secrets.token_hex(16),
           JWT_SECRET=secrets.token_hex(32), COMPOSE_PROFILES="")
ENV["REDISCLI_AUTH"] = ENV["REDIS_PASSWORD"]
ENV.setdefault("REDIS_HA_PREFIX", "172.29.87")
DC = ["docker", "compose", "--project-name", PROJECT, "--env-file", "docker/.env.example",
      "-f", "docker/docker-compose.yml", "-f", "docker/docker-compose.sentinel.yml"]


def run(*cmd, check=True, timeout=90):
    result = subprocess.run(cmd, cwd=ROOT, env=ENV, capture_output=True, timeout=timeout,
                            text=True, encoding="utf-8", errors="replace")
    if check and result.returncode:
        raise RuntimeError(f"{cmd[0]} failed: {result.stderr[-500:]}")
    return result.stdout.strip()


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def wait_for(description, predicate, seconds=60):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.5)
    raise TimeoutError(description)


def cli(node, *args):
    port = "26379" if node in SENTINELS else "6379"
    return run(*DC, "exec", "-T", "-e", "REDISCLI_AUTH", node, "redis-cli",
               "--raw", "-p", port, *args, timeout=8)


def start():
    run(*DC, "up", "-d", "--no-deps", "--wait", "--wait-timeout", "75",
        *DATA, *SENTINELS, timeout=160)


def run_probe(temp, services):
    jars = list((ROOT / "ticket-services/ticket-gateway/target").glob("ticket-gateway-*.jar"))
    require(len(jars) == 1, "Package the gateway with JDK 21 first")
    with zipfile.ZipFile(jars[0]) as jar:
        for name in jar.namelist():
            if name.startswith("BOOT-INF/lib/") and name.endswith(".jar"):
                jar.extract(name, temp)
    run("javac", "-proc:none", "-encoding", "UTF-8", "-cp", str(temp / "BOOT-INF/lib/*"),
        "-d", str(temp), "tools/ci/RedisSentinelProbe.java")
    config = services["gateway"]["environment"]
    keys = ["SPRING_DATA_REDIS_SENTINEL_" + option for option in ("MASTER", "NODES", "PASSWORD")]
    for name in CLIENTS:
        client = services[name]["environment"]
        require(all(client[key] == config[key] for key in keys) and
                client["REDIS_PASSWORD"] == ENV["REDIS_PASSWORD"], f"Bad client config: {name}")
    ENV.update({key: config[key] for key in keys})
    ENV["SPRING_DATA_REDIS_PASSWORD"] = ENV["REDIS_PASSWORD"]
    flags = [arg for key in keys + ["SPRING_DATA_REDIS_PASSWORD"] for arg in ("-e", key)]
    run("docker", "run", "-d", "--name", PROBE, "--network", PROJECT + "_redis-ha",
        *flags, "-e", "SPRING_DATA_REDIS_TIMEOUT=3s", "-v", f"{temp}:/probe:ro",
        "eclipse-temurin:21-jre", "java", "-XX:ActiveProcessorCount=2", "-cp",
        "/probe:/probe/BOOT-INF/lib/*", "RedisSentinelProbe", timeout=150)


def main():
    config = json.loads(run(*DC, "config", "--format", "json"))
    services = config["services"]
    require(config["name"] == PROJECT, "Unexpected Compose project")
    for name in DATA + SENTINELS:
        require(not services[name].get("ports") and not services[name].get("container_name"),
                f"Non-isolated service: {name}")
    addresses = {name: services[name]["networks"]["redis-ha"]["ipv4_address"] for name in DATA}

    def agree(master):
        return all(cli(node, "SENTINEL", "get-master-addr-by-name", "ticket-master").splitlines()
                   == [addresses[master], "6379"] for node in SENTINELS)

    def replicated(master):
        return "connected_slaves:2" in cli(master, "INFO", "replication") and all(
            "master_link_status:up" in cli(node, "INFO", "replication")
            for node in DATA if node != master)

    with tempfile.TemporaryDirectory(dir=ROOT / "tools/ci") as directory:
        try:
            start()
            wait_for("initial replication", lambda: agree("redis") and replicated("redis"))
            run_probe(Path(directory), services)
            wait_for("Spring client startup", lambda: "PROBE_OK" in run("docker", "logs", PROBE))
            require(cli("redis", "SET", "probe:before", "saved") == "OK", "Cannot write")
            wait_for("replicated marker", lambda: all(cli(n, "GET", "probe:before") == "saved"
                                                      for n in DATA))
            started = time.monotonic()
            run(*DC, "stop", "-t", "3", "redis")
            wait_for("replica promotion", lambda: any(agree(n) for n in DATA[1:]))
            master = next(n for n in DATA[1:] if agree(n))
            require(cli(master, "GET", "probe:before") == "saved", "Replicated marker missing")
            previous = cli(master, "GET", "probe:reactive")
            wait_for("same Spring process reconnecting",
                     lambda: cli(master, "GET", "probe:reactive") not in ("", previous))
            print(f"Promoted {master}, Spring writes observed after {time.monotonic() - started:.1f}s")
            require(cli(master, "SET", "probe:after", "saved") == "OK", "New primary not writable")
            run(*DC, "start", "redis")
            wait_for("former master rejoining", lambda: replicated(master) and
                     cli("redis", "GET", "probe:after") == "saved")
            run("docker", "rm", "-f", PROBE)
            run(*DC, "down", "-t", "5")
            start()
            wait_for("persisted election", lambda: agree(master) and replicated(master))
            require(all(cli(n, "GET", "probe:after") == "saved" for n in DATA), "Lost persisted data")
            print("PASS: replication, failover, client reconnect, old primary rejoin and restart")
        finally:
            run("docker", "rm", "-f", PROBE, check=False)
            run(*DC, "down", "-v", "-t", "5")


if __name__ == "__main__":
    main()
