"""Check per-class counters in JaCoCo XML, without rounding percentages."""
import sys
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
LIMITS = {"LINE": 90, "BRANCH": 80}


def check_class(node):
    counts = {c.get("type"): (int(c.get("covered")), int(c.get("missed")))
              for c in node.findall("counter")}
    failures = []
    for kind, minimum in LIMITS.items():
        hits, misses = counts.get(kind, (0, 0))
        if not hits + misses and kind == "BRANCH":
            continue
        print(node.get("name"), kind, f"{hits}/{hits + misses}")
        if not hits or 100 * hits < minimum * (hits + misses):
            failures.append(f"{node.get('name')} {kind} below {minimum}%")
    return failures


def main():
    required = set(Path(__file__).with_name("coverage-classes.txt").read_text().split())
    if not required:
        sys.exit("Empty coverage scope")
    errors = []
    for report in ROOT.glob("ticket-*/ticket-*/target/site/jacoco/jacoco.xml"):
        for node in ET.parse(report).iter("class"):
            name = node.get("name").replace("/", ".")
            if name in required:
                required.remove(name)
                errors.extend(check_class(node))
    errors.extend(f"No coverage data for {name}" for name in sorted(required))
    for report in ROOT.glob("ticket-*/ticket-*/target/surefire-reports/TEST-*.xml"):
        suite = ET.parse(report).getroot()
        if int(suite.get("skipped", 0)):
            errors.append(f"Skipped mandatory test in {report.name}")
    if errors:
        sys.exit("\n".join(errors))


if __name__ == "__main__":
    main()
