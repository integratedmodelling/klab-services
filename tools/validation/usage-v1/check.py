"""Independent stage 0 examples and optional comparison with normalized collector output."""
import argparse
import calendar
import difflib
import gzip
import json
from collections import Counter
from datetime import date
from fractions import Fraction
from pathlib import Path

HERE = Path(__file__).resolve().parent
STATEMENT = HERE.parents[2] / "docs/examples/statistics-credits.json"


def compare(actual, expected, label):
    def fmt(obj):
        return json.dumps(obj, sort_keys=True, indent=2).splitlines(keepends=True)
    diff = list(difflib.unified_diff(fmt(expected), fmt(actual), "expected", label))
    if diff:
        raise SystemExit("".join(diff))


def reference():
    """Small logical domains only. A production collector must not enumerate individual cells."""
    def root(name, *lines, account="tester", **extra):
        return dict(root=name, account=account, lines=list(lines), **extra)

    def cells(asset, count, *outputs):
        return [asset, "cellStep", count, list(outputs)]

    monthly = []
    end = date(2014, 1, 1)
    for _ in range(12):
        end = end.replace(day=calendar.monthrange(end.year, end.month)[1])
        end = date.fromordinal(end.toordinal() + 1)
        monthly.append(root(end.isoformat(), cells("erosion", 3, "101")))

    # 4 x 3, corners 0 and 11 masked. Partition overlap, retry and halo never add cells.
    active = set(range(12)) - {0, 11}
    left, right = set(range(7)), set(range(5, 12))
    owned = ((left | right | left) & active)
    # First pass visits all 10 active cells, second pass skips two more, on two dates.
    work = sum(len(owned - skipped) for _ in range(2) for skipped in (set(), {1, 2}))
    return {"meter": 1, "scenarios": {
        "init": [root(f"init-{value}", cells("fixture.input-quantifier", 3, "quality"))
                 for value in (0, 7)],
        "multiOutput": [root("retry", cells("fixture.atomic", 3, "first", "second"))],
        "monthly": monthly,
        "readReuse": [],
        "writeReuse": [root("perception", account="guest-1", reason="reuse")],
        "failed": [],
        "cancelled": [],
        "noModel": [root("decision", reason="noModel")],
        "partitioned": [root("grid", cells("model", work, "grid"))],
        "members": [root("classify", ["classifier", "memberStep", 1, ["43"]])],
        "relationships": [root("connect", ["linker", "relationshipStep", 2, ["ab", "bc"]],
                               account="system")],
        "scalar": [root("scalar", ["procedure", "scalarCall", 1, ["result"]],
                        account="anonymous-1")],
        "resource": [root("delivery", ["raster", "deliveredByte", 3 * 2 * 2 * 4, ["grid"]],
                          ["lookup", "resourceUse", 1, ["table"]])],
        "render": [root("publication", ["interactive-report", "render", 1, ["artifact"]])],
        "missing": [root("unresolved", cells("model", 3, "grid"), account=None,
                         reason="pendingIdentity")],
    }}


def factor(rules, subject, asset=None):
    """Select one override in a single role for the specified subject snapshot."""
    matches = {}
    for rule in rules:
        target = rule.get("asset")
        if target != asset and not (asset and target == asset[:2]):
            continue
        if "user" in rule and rule["user"] != subject["id"]:
            continue
        if "group" in rule and rule["group"] not in subject["groups"]:
            continue
        key = (target == asset, "user" in rule, "group" in rule, rule.get("priority", 0))
        value = Fraction(rule["factor"])
        if value < 0 or key in matches:
            raise ValueError("Invalid or ambiguous factor")
        matches[key] = value
    return matches[max(matches)] if matches else Fraction(1)


def allocate(values):
    """Return exact event microcredits split by largest remainder, then line order."""
    scaled = [v * 1_000_000 for v in values]
    result = [int(v) for v in scaled]
    extra = round(sum(scaled)) - sum(result)
    order = sorted(range(len(values)), key=lambda i: result[i] - scaled[i])
    for i in order[:extra]:
        result[i] += 1
    return result


def statement():
    fixture = json.loads(STATEMENT.read_text(encoding="utf-8"))
    policy = fixture["illustrativePolicy"]
    rules = policy["factors"]
    charges = {}
    sizes = []
    for batch in fixture["batches"]:
        payload = json.dumps(batch, separators=(",", ":"), sort_keys=True).encode()
        sizes.append((len(payload), len(gzip.compress(payload, compresslevel=6, mtime=0))))
        for event in batch["events"]:
            subject = batch["subjects"][event["subject"]]
            amounts = []
            for line in event["lines"]:
                rate = policy["rates"][line["unit"]]
                value = Fraction(line["quantity"], rate["per"]) * Fraction(rate["credits"])
                value *= factor(rules, subject)
                for role in (line["asset"], event.get("app"), line.get("template")):
                    if role is not None:
                        value *= factor(rules, subject, batch["assets"][role])
                amounts.append(value)
            charges[event["id"]] = allocate(amounts)
    compare(charges, {"701": [54_000_000, 900_000], "718": [], "render-1": [9_000_000]},
            "line microcredits")
    totals = {key: sum(lines) for key, lines in charges.items()}
    totals["total"] = sum(totals.values())
    compare({k: f"{v // 1000000}.{v % 1000000:06d}" for k, v in totals.items()},
            fixture["expectedCredits"], "statement")
    print("Statement OK, 63.900000 credits. Batch bytes (JSON, gzip):", sizes)


def boundaries():
    user = {"id": "u", "groups": ["b", "a"]}
    asset = ["model", "m", "7"]
    rules = [{"group": "a", "priority": 2, "factor": "0.5"},
             {"group": "b", "priority": 1, "factor": "2"},
             {"asset": asset[:2], "user": "u", "factor": "3"},
             {"asset": asset, "factor": "4"}]
    compare([str(factor(rules, user, target)) for target in
             (None, asset, asset[:2] + ["8"], ["model", "other", "1"])],
            ["1/2", "4", "3", "1"], "factor precedence")
    compare(str(factor(rules + [{"user": "u", "factor": "0"}], user)), "0", "waiver")
    for invalid in (rules + [rules[0]], [{"factor": "-1"}]):
        try:
            factor(invalid, user)
        except ValueError:
            continue
        raise SystemExit("Expected invalid rule rejection")
    half = Fraction(1, 2_000_000)
    compare([allocate([half] * n) for n in (1, 2, 3, 5)],
            [[0], [1, 0], [1, 1, 0], [1, 1, 0, 0, 0]], "rounding")


def incident_counts(fixture):
    requests = {r["id"]: r for r in fixture["requests"]}
    incidents = {}
    for row in fixture["deliveries"]:
        # All rows in this example share a producer, issuer and epoch.
        if incidents.setdefault(row["id"], row) != row:
            raise ValueError("Conflicting incident ID")
        if row["definition"] not in fixture["definitions"]:
            raise ValueError("Unknown incident definition")
        if "request" in row:
            request = requests[row["request"]]
            if "commit" in row and row["commit"] not in request["commits"]:
                raise ValueError("Incident references an unrelated commit")
    counts = Counter(row["definition"] for row in incidents.values())
    affected = {row.get("request") for row in incidents.values()}
    return {
        "occurrences": len(incidents),
        "distinctSignatures": len(counts),
        "perSignature": counts,
        "failedRequests": sum(r["outcome"] == "failed" for r in requests.values()),
        "successfulRequestsWithIncidents": sum(
            r["outcome"] == "success" and r["id"] in affected for r in requests.values()),
        "commits": sum(len(r["commits"]) for r in requests.values()),
        "unscopedIncidents": sum("request" not in row for row in incidents.values()),
    }


def incidents():
    fixture = json.loads((HERE / "incidents.json").read_text(encoding="utf-8"))
    fixture["deliveries"] += list(reversed(fixture["deliveries"]))
    compare(incident_counts(fixture), fixture["expected"], "incident replay")
    fixture["deliveries"].append(dict(fixture["deliveries"][0], severity="critical"))
    try:
        incident_counts(fixture)
    except ValueError as exc:
        if str(exc) != "Conflicting incident ID":
            raise
    else:
        raise SystemExit("Conflicting event silently accepted")
    print("Incident replay OK, 5 occurrences, 4 signatures, 2 successes with incidents")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--actual", type=Path, help="normalized results for all stage 0 scenarios")
    args = parser.parse_args()
    expected = json.loads((HERE / "expected.json").read_text(encoding="utf-8"))
    compare(reference(), expected, "reference")
    boundaries()
    statement()
    incidents()
    print(len(expected["scenarios"]), "reference scenarios OK")
    if args.actual:
        compare(json.loads(args.actual.read_text(encoding="utf-8")), expected, "collector")
        print("Collector comparison OK")
