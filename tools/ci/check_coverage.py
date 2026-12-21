"""Check per-class counters in JaCoCo XML, without rounding percentages."""
import argparse
import subprocess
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


def changed_business_classes(base):
    if not base or not base.strip("0"):
        return set()
    output = subprocess.check_output(
        ["git", "diff", "--name-only", "--diff-filter=ACMR", base, "HEAD", "--", "*.java"],
        cwd=ROOT, text=True)
    changed = set()
    for path in output.splitlines():
        _, _, java = path.partition("/src/main/java/")
        if java and any(part in java for part in ("/service/impl/", "/rule/", "/job/")):
            changed.add(java.removesuffix(".java").replace("/", "."))
    return changed


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", help="Git revision before this change")
    args = parser.parse_args()
    required = set(Path(__file__).with_name("coverage-classes.txt").read_text().split())
    if not required:
        sys.exit("Empty coverage scope")
    required.update(changed_business_classes(args.base))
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
