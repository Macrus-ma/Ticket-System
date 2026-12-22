"""Summarize the redacted Jaeger export produced by SeatContentionIT."""
import json
import math
import sys
from collections import Counter, defaultdict
from pathlib import Path


def percentile(values, p):
    return sorted(values)[math.ceil(len(values) * p / 100) - 1]


def summary(path):
    traces = json.loads(path.read_text(encoding="utf-8"))
    operations = defaultdict(list)
    waits = defaultdict(list)
    services = Counter()
    for trace in traces:
        spans = {s["id"]: s for s in trace["spans"]}
        services.update({s["service"] for s in spans.values()})
        for s in spans.values():
            name = s["name"]
            if "mapper" in s:
                name = s["mapper"].split(".")[-2:]
                name = ".".join(name)
            if name == "hikari.acquire":
                parent = spans.get(s["parent"], {})
                caller = ".".join(parent.get("mapper", parent.get("name", "unknown")).split(".")[-2:])
                name += " / " + caller
                if s["us"] > 0:
                    waits[s["pool"]].append((s["start"], 1, caller))
                    waits[s["pool"]].append((s["start"] + s["us"], -1, caller))
            operations[s["service"], name].append(s["us"] / 1000)
    print("Responses with trace ID", len(traces), "services", dict(services))
    print("service operation count total_ms P50_ms P95_ms max_ms")
    for key, values in sorted(operations.items(), key=lambda pair: -sum(pair[1])):
        print(*key, len(values), *[round(v, 2) for v in
              (sum(values), percentile(values, 50), percentile(values, 95), max(values))])
    # Span callbacks use millisecond wall time. This peak estimates overlapping
    # acquisitions, not the exact pending gauge sampled independently by Hikari.
    for pool, events in waits.items():
        active, peak = Counter(), Counter()
        for _, delta, caller in sorted(events):
            active[caller] += delta
            if active.total() > peak.total():
                peak = +active
        print(pool, "peak simultaneous acquisitions", peak.total(), dict(peak))


if __name__ == "__main__":
    summary(Path(sys.argv[1]))
