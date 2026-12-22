"""Compare six isolated SeatContentionIT user ID runs, with A as baseline."""
import json
import statistics
import sys
from collections import Counter
from pathlib import Path


def read_round(path):
    report = json.loads(path.read_text(encoding="utf-8"))
    traces = json.loads(path.with_suffix(".json.traces.json").read_text(encoding="utf-8"))
    metrics = report["delta"]
    peak = report["peak"]
    pools = sorted(key[:-4] for key in report if key.endswith(".max"))
    users = [0] * 8
    for pair in report["userBuckets"].split(","):
        bucket, count = map(int, pair.split(":"))
        users[bucket] = count
    requests = report["requestTables"]
    orders = report["orderTables"]
    if len(pools) != 2 or any(report[p + ".max"] != 10 for p in pools):
        raise ValueError(f"{path}: expected two pools of ten")
    if not (sum(users) == 500 and sum(requests) == metrics["COUNT_INSERT"]
            and sum(orders) == report["orders"] == report["seats"] == report["matchedDeductions"] == 50
            and len(orders) == len(requests) == 8
            and all(o <= r <= u for o, r, u in zip(orders, requests, users))
            and report["matched"] and report["deducted:released:remaining"] == "50:0:0"):
        raise ValueError(f"{path}: check account, request and inventory counts")
    if path.parent.name.endswith("B") and (max(users) > 75 or not 225 <= sum(users[:4]) <= 275):
        raise ValueError(f"{path}: registration distribution outside limits")
    counts = Counter()
    stages = []
    for trace in traces:
        spans = {s["id"]: s for s in trace["spans"]}
        durations = Counter()
        for span in spans.values():
            durations[span["service"], span["name"]] += span["us"] / 1000
            if span["name"] == "hikari.acquire":
                parent = spans.get(span["parent"], {})
                counts[".".join(parent.get("mapper", "unattributed").split(".")[-2:])] += span["us"] / 1e6
        stages.append((trace["ms"], durations["ticket-gateway", "evalsha"],
                       durations["ticket-trade-service", "hikari.acquire"],
                       durations["ticket-program-service", "http post /internal/programs/stock/deduct"]))
    tail = sorted(stages, reverse=True)[:25]
    row = {"round": path.parent.name, "users": users, "requests": requests, "orders": orders,
           "tail25Means": [statistics.mean(column) for column in zip(*tail)],
           "traceCount": len(traces), "initial": report["initial"], "final": report["final"],
           "allMs": report["allMs"], "successMs": report["successMs"],
           "pending": max(peak[p + ".pending"] for p in pools),
           "p95": report["allMs"][1], "successP95": report["successMs"][1],
           "mysqlCpuPct": metrics["mysqlCpuUs"] / (report["seconds"] * 10000),
           "rowLockMs": metrics["Innodb_row_lock_time"], "rowLocks": metrics["Innodb_row_lock_waits"],
           "connections": peak["mysqlConnections"], "historySec": metrics["history.TOTAL_TIME"],
           "registerSec": metrics["register.TOTAL_TIME"], "precheckHits": metrics.get("busy.COUNT", 0),
           "acquireSec": sum(metrics[p + ".acquire.TOTAL_TIME"] for p in pools),
           "acquireByMapperSec": dict(counts)}
    for pool in pools:
        row[pool] = [peak[pool + ".active"], peak[pool + ".pending"],
                     metrics[pool + ".acquire.COUNT"], metrics[pool + ".acquire.TOTAL_TIME"],
                     metrics[pool + ".usage.TOTAL_TIME"], metrics[pool + ".timeout.COUNT"]]
    for name in ("Execute", "commit"):
        events = [e for e in report["orderSql"] if e["event"].endswith("/" + name)]
        row[name] = [sum(e[field] for e in events) for field in ("count", "totalMs", "over100ms")]
    return row


def compare(directory):
    rows = [read_round(directory / name / "61002-T-500.json")
            for name in ("1A", "2B", "3B", "4A", "5A", "6B")]
    for row in rows:
        print(json.dumps(row))
    for field in ("pending", "p95", "successP95", "acquireSec", "historySec", "registerSec",
                  "mysqlCpuPct", "rowLockMs", "rowLocks", "connections", "precheckHits"):
        a, b = (statistics.median(r[field] for r in rows if r["round"].endswith(group)) for group in "AB")
        print(field, round(a, 2), round(b, 2), f"{1 - b / a:.1%}" if a else "n/a")


if __name__ == "__main__":
    compare(Path(sys.argv[1]))
