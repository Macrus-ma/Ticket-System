"""Prevent successful builds with missing, empty, failed or skipped required suites."""
import argparse
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
SUITES = {
    "integration": [
        "ChangeSettlementIT", "CommerceIT", "ConcurrencyIT", "NotificationOutageIT",
        "NotificationSmtpIT", "PayReconcileIT", "RedisLuaIT", "SeatRedisFailoverIT", "TicketIT", "SmtpNotificationIT",
    ],
    "browser": ["BrowserPurchaseIT"],
    "reranker": ["OnnxCrossEncoderRerankerRealModelTest"],
}


def require_suite(report):
    suite = ET.parse(report).getroot()
    tests = int(suite.get("tests", 0))
    if tests == 0 or any(int(suite.get(key, 0)) for key in ("skipped", "failures", "errors")):
        raise SystemExit(f"Required suite did not pass in full: {report.name}")
    print(f"{suite.get('name')}: {tests} passed")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("group", choices=SUITES)
    group = parser.parse_args().group
    directory = "surefire-reports" if group == "reranker" else "failsafe-reports"
    for name in SUITES[group]:
        module = ROOT / "ticket-integration"
        if group == "reranker":
            module = ROOT / "ticket-services/ticket-agent-service"
        elif name == "SmtpNotificationIT":
            module = ROOT / "ticket-services/ticket-notification-service"
        reports = list((module / "target" / directory).glob(f"TEST-*.{name}.xml"))
        if len(reports) != 1:
            raise SystemExit(f"Expected exactly one report for {name}, found {len(reports)}")
        require_suite(reports[0])


if __name__ == "__main__":
    main()
