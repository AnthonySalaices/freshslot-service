#!/usr/bin/env python3
"""PRD gap analysis: acceptance criteria vs. what the gating suite actually tests.

Reads the five PRDs in docs/prd/, the decision tables + test registry in the
sibling freshslot test repo, and the latest Failsafe reports, then answers:

  * Which acceptance criteria have NO test coverage at all?  (the gaps)
  * For covered ACs — did their linked cases pass on the last run?
  * Reverse direction: decision-table rows no PRD claims, rows claimed by
    more than one PRD, and registry entries with no product-side trace.

Output: a self-contained HTML dashboard + a console summary. Stdlib only.
Like the coverage dashboard, this tool never gates: exit code reflects
generation success, not analysis findings.
"""

from __future__ import annotations

import argparse
import csv
import html
import io
import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

CASE_ID = re.compile(
    r"(?<!FS-)(?<!FS2-)\b(?:AVAIL|CUT|CAP|RSC|HRZ|BLK"
    r"|STO|POOL|DRN|RXR|OND|CAR|HLD|IDM|WLT|FEE|SNP|PKT)-\d{3}\b")
REGISTRY_ID = re.compile(r"\bFS2?-[A-Z]+-\d{3}\b")
IT_CLASS = re.compile(r"\b[A-Z][A-Za-z]+IT\b")
AC_REF = re.compile(r"\bAC-\d+\.\d+\b")
AC_HEAD = re.compile(r"\*\*AC-(\d+\.\d+)\s*\(([^)]+)\)\.\*\*", re.S)
PRD_TITLE = re.compile(r"^#\s*PRD\s*(\d+)\s*—\s*(.+?)\s*$", re.M)
INVOCATION = re.compile(r"^(\w+)\([^)]*\)\[(\d+)\]$")

# Engineering-tier registry families: schema pins, parity, drift demo, smoke
# journey. These guard the *machinery*, not a product behavior, so "no PRD
# trace" is expected for them, not a finding.
ENGINEERING_FAMILIES = {"SMOKE", "CONTRACT", "PARITY", "DRIFT"}

STATUS_ORDER = {"FAILING": 0, "NOT RUN": 1, "PASSING": 2}


class Ac:
    def __init__(self, prd_no, prd_title, ac_id, title, body):
        self.prd_no = prd_no
        self.prd_title = prd_title
        self.ac_id = ac_id
        self.title = title
        self.body = body
        deferred = re.search(r"traced\s+in\s+PRD", body) is not None
        self.case_ids = [] if deferred else sorted(set(CASE_ID.findall(body)))
        self.referenced_case_ids = sorted(set(CASE_ID.findall(body))) if deferred else []
        self.registry_ids = sorted(set(REGISTRY_ID.findall(body)))
        self.it_classes = sorted(set(IT_CLASS.findall(body)))
        self.ac_refs = sorted(set(r for r in AC_REF.findall(body)) - {f"AC-{ac_id}"})
        self.inherited_from = []   # AC ids whose coverage this AC shares
        self.status = None         # PASSING | FAILING | NOT RUN | GAP
        self.evidence = []         # human-readable trace list

    def has_direct_coverage(self):
        return bool(self.case_ids or self.registry_ids or self.it_classes)


def parse_prds(prd_dir: Path):
    acs, prds = {}, {}
    for f in sorted(prd_dir.glob("*.md")):
        text = f.read_text(encoding="utf-8")
        m = PRD_TITLE.search(text)
        if not m:
            continue
        prd_no, prd_title = int(m.group(1)), m.group(2)
        prds[prd_no] = prd_title
        heads = list(AC_HEAD.finditer(text))
        for i, h in enumerate(heads):
            end = heads[i + 1].start() if i + 1 < len(heads) else text.find("\n## ", h.end())
            body = text[h.end():end if end != -1 else len(text)]
            ac = Ac(prd_no, prd_title, h.group(1), h.group(2), body)
            acs[f"AC-{ac.ac_id}"] = ac
    return prds, acs


def parse_registry(path: Path):
    """The registry's deliberately simple YAML subset — no yaml module needed."""
    entries, current = {}, None
    for line in path.read_text(encoding="utf-8").splitlines():
        if m := re.match(r"^  - id:\s*(\S+)", line):
            current = {"id": m.group(1), "tests": [], "tier": "", "decision_table": None}
            entries[current["id"]] = current
        elif current is None:
            continue
        elif m := re.match(r"^    tier:\s*(\S+)", line):
            current["tier"] = m.group(1)
        elif m := re.match(r"^    decision_table:\s*(\S+)", line):
            current["decision_table"] = None if m.group(1) == "null" else Path(m.group(1)).name
        elif m := re.match(r"^      - ([\w.]+#\w+)", line):
            current["tests"].append(m.group(1))
    return entries


def parse_tables(tables_dir: Path):
    """caseId -> (table file, row number 1-based within data rows)."""
    rows = {}
    for f in sorted(tables_dir.glob("*.csv")):
        for n, row in enumerate(csv.DictReader(io.StringIO(f.read_text(encoding="utf-8"))), start=1):
            case = (row.get("caseId") or "").strip()
            if case:
                rows[case] = (f.name, n)
    return rows


def parse_reports(reports_dir: Path):
    """(classname, methodname) -> {invocation index (0 = unparameterized): status}."""
    outcomes = defaultdict(dict)
    for f in reports_dir.glob("TEST-*.xml"):
        for tc in ET.parse(f).getroot().iter("testcase"):
            name, cls = tc.get("name", ""), tc.get("classname", "")
            if m := INVOCATION.match(name):
                method, idx = m.group(1), int(m.group(2))
            else:
                method, idx = name.split("(")[0], 0
            if tc.find("failure") is not None or tc.find("error") is not None:
                status = "FAILING"
            elif tc.find("skipped") is not None:
                status = "NOT RUN"
            else:
                status = "PASSING"
            prev = outcomes[(cls.rsplit(".", 1)[-1], method)].get(idx)
            if prev is None or STATUS_ORDER[status] < STATUS_ORDER[prev]:
                outcomes[(cls.rsplit(".", 1)[-1], method)][idx] = status
    return outcomes


def worst(statuses):
    statuses = [s for s in statuses if s]
    if not statuses:
        return "NOT RUN"
    return min(statuses, key=lambda s: STATUS_ORDER[s])


def build(args):
    prds, acs = parse_prds(args.prd_dir)
    registry = parse_registry(args.registry)
    table_rows = parse_tables(args.tables)
    outcomes = parse_reports(args.reports)

    # table file -> (ClassIT, method) via the registry's decision_table links
    table_executor = {}
    for entry in registry.values():
        if entry["decision_table"]:
            cls_method = entry["tests"][0].rsplit(".", 1)[-1]
            table_executor[entry["decision_table"]] = tuple(cls_method.split("#"))

    def case_status(case_id):
        table, row_no = table_rows[case_id]
        cls, method = table_executor[table]
        return outcomes.get((cls, method), {}).get(row_no, "NOT RUN")

    def registry_status(reg_id):
        statuses = []
        for t in registry[reg_id]["tests"]:
            cls, method = t.rsplit(".", 1)[-1].split("#")
            per = outcomes.get((cls, method), {})
            statuses.append(worst(per.values()) if per else "NOT RUN")
        return worst(statuses)

    # Coverage inheritance across explicit AC cross-references (one fixpoint pass:
    # the graph is tiny and links are single-hop by construction).
    changed = True
    while changed:
        changed = False
        for ac in acs.values():
            for ref in ac.ac_refs:
                other = acs.get(ref)
                if not other:
                    continue
                for a, b in ((ac, other), (other, ac)):
                    if a.has_direct_coverage() and not b.has_direct_coverage() \
                            and f"AC-{a.ac_id}" not in b.inherited_from:
                        b.inherited_from.append(f"AC-{a.ac_id}")
                        changed = True

    unknown_case_ids = []

    # Pass 1: ACs with direct coverage.
    for ac in acs.values():
        statuses, evidence = [], []
        for c in ac.case_ids:
            if c not in table_rows:
                unknown_case_ids.append((f"AC-{ac.ac_id}", c))
                continue
            statuses.append(case_status(c))
            evidence.append(c)
        for r in ac.registry_ids:
            if r in registry:
                statuses.append(registry_status(r))
                evidence.append(r)
        for it in ac.it_classes:
            per = {k: v for k, v in outcomes.items() if k[0] == it}
            if per and not ac.registry_ids:   # registry ref already covers its ITs
                statuses.append(worst(s for m in per.values() for s in m.values()))
                evidence.append(it)
        if statuses:
            ac.status = worst(statuses)
        ac.evidence = evidence

    # Pass 2: ACs whose only coverage is inherited from a cross-referenced AC.
    for ac in acs.values():
        if ac.status is None and ac.inherited_from:
            sources = [acs[src] for src in ac.inherited_from if acs[src].status]
            ac.status = worst([s.status for s in sources]) if sources else "NOT RUN"
            ac.evidence = [f"via {src}" for src in ac.inherited_from]
        elif ac.status is None:
            ac.status = "GAP"

    # Reverse checks -------------------------------------------------------
    owner_by_case = defaultdict(list)
    for ac in acs.values():
        for c in ac.case_ids:
            owner_by_case[c].append(ac)
    untraced_rows = sorted(c for c in table_rows if c not in owner_by_case)
    cross_prd_dupes = sorted(
        (c, sorted({a.prd_no for a in owners}))
        for c, owners in owner_by_case.items()
        if len({a.prd_no for a in owners}) > 1
    )

    referenced_registry = {r for ac in acs.values() for r in ac.registry_ids}
    traced_tables = {table_rows[c][0] for c in owner_by_case}
    registry_no_prd, engineering = [], []
    for rid, entry in registry.items():
        family = rid.split("-")[1]
        reachable = rid in referenced_registry or (
            entry["decision_table"] and entry["decision_table"] in traced_tables)
        if reachable:
            continue
        (engineering if family in ENGINEERING_FAMILIES else registry_no_prd).append(rid)

    return {
        "prds": prds, "acs": acs,
        "gaps": [ac for ac in acs.values() if ac.status == "GAP"],
        "untraced_rows": untraced_rows,
        "cross_prd_dupes": cross_prd_dupes,
        "unknown_case_ids": unknown_case_ids,
        "registry_no_prd": sorted(registry_no_prd),
        "engineering_no_prd": sorted(engineering),
        "total_rows": len(table_rows),
        "traced_row_count": len(owner_by_case),
        "registry": registry,
    }


# --------------------------------------------------------------------- html

CSS = """
:root { --surface:#fcfcfb; --page:#f9f9f7; --ink:#0b0b0b; --ink2:#52514e;
  --muted:#898781; --grid:#e1e0d9; --bar:#2a78d6;
  --good:#0ca30c; --warn:#fab219; --crit:#d03b3b; }
@media (prefers-color-scheme: dark) {
  :root { --surface:#1a1a19; --page:#0d0d0d; --ink:#ffffff; --ink2:#c3c2b7;
    --grid:#2c2c2a; --bar:#3987e5; } }
* { box-sizing:border-box; }
body { margin:0; padding:24px; background:var(--page); color:var(--ink);
  font:15px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif; }
main { max-width:1080px; margin:0 auto; }
h1 { font-size:22px; margin:0 0 4px; } h2 { font-size:17px; margin:32px 0 10px; }
.sub { color:var(--ink2); margin:0 0 20px; }
.cards { display:flex; gap:12px; flex-wrap:wrap; margin:18px 0; }
.tile { background:var(--surface); border:1px solid var(--grid); border-radius:8px;
  padding:12px 18px; min-width:150px; }
.tile .n { font-size:26px; font-weight:650; } .tile .l { color:var(--ink2); font-size:13px; }
.gap-card { background:var(--surface); border:1px solid var(--crit); border-left:4px solid var(--crit);
  border-radius:8px; padding:12px 16px; margin:10px 0; }
.gap-card .where { color:var(--ink2); font-size:13px; }
table { width:100%; border-collapse:collapse; background:var(--surface);
  border:1px solid var(--grid); border-radius:8px; overflow:hidden; }
.tblwrap { overflow-x:auto; }
th, td { text-align:left; padding:8px 12px; border-top:1px solid var(--grid);
  font-size:14px; vertical-align:top; }
th { color:var(--ink2); font-weight:600; border-top:none; font-size:13px; }
.chip { display:inline-flex; align-items:center; gap:6px; font-size:13px;
  font-weight:600; white-space:nowrap; }
.chip .dot { width:9px; height:9px; border-radius:50%; }
.PASSING .dot { background:var(--good); } .PASSING { color:var(--ink); }
.FAILING .dot { background:var(--crit); }
.GAP .dot { background:var(--crit); }
.NOTRUN .dot { background:var(--warn); }
.trace { color:var(--ink2); font-size:13px; }
.barwrap { background:var(--grid); border-radius:4px; height:8px; width:220px;
  display:inline-block; vertical-align:middle; margin-right:10px; overflow:hidden; }
.bar { display:block; background:var(--bar); height:8px; border-radius:4px 0 0 4px; }
.bar.full { border-radius:4px; }
.barline { margin:6px 0 12px; color:var(--ink2); font-size:13px; }
.ok { color:var(--ink2); }
footer { color:var(--muted); font-size:12px; margin-top:36px; }
code { background:var(--surface); border:1px solid var(--grid); border-radius:4px;
  padding:0 4px; font-size:13px; }
"""

CHIP = {
    "PASSING": ("PASSING", "✓ covered · passing", "PASSING"),
    "FAILING": ("FAILING", "✖ covered · FAILING", "FAILING"),
    "NOT RUN": ("NOTRUN", "◌ covered · not run", "NOT RUN"),
    "GAP": ("GAP", "⚠ GAP — no test coverage", "GAP"),
}


def render(result, out: Path, reports_dir: Path):
    e = html.escape
    acs = sorted(result["acs"].values(), key=lambda a: tuple(map(int, a.ac_id.split("."))))
    total, gaps = len(acs), result["gaps"]
    passing = sum(1 for a in acs if a.status == "PASSING")

    parts = [f"<!-- generated by tools/prd_gap_analysis.py -->\n<style>{CSS}</style>",
             "<main><h1>PRD ⇄ suite gap analysis</h1>",
             f"<p class='sub'>freshslot-service — acceptance criteria traced against decision tables, "
             f"test registry, and the latest Failsafe run ({e(str(reports_dir))}).</p>"]

    parts.append("<div class='cards'>")
    for n, l in [(total, "acceptance criteria"), (passing, "covered &amp; passing"),
                 (len(gaps), "coverage gaps"),
                 (f"{result['traced_row_count']}/{result['total_rows']}", "decision rows traced")]:
        parts.append(f"<div class='tile'><div class='n'>{n}</div><div class='l'>{l}</div></div>")
    parts.append("</div>")

    parts.append("<h2>Coverage gaps</h2>")
    if gaps:
        for ac in sorted(gaps, key=lambda a: a.ac_id):
            flat = " ".join(ac.body.split())
            cut = flat.find(". ")
            first_line = e(flat[:cut + 1] if 0 < cut < 220 else flat[:220])
            parts.append(
                f"<div class='gap-card'><span class='chip GAP'><span class='dot'></span>"
                f"⚠ GAP — no test coverage</span> &nbsp; <b>AC-{ac.ac_id} ({e(ac.title)})</b>"
                f"<div class='where'>PRD {ac.prd_no} — {e(ac.prd_title)}</div>"
                f"<div>{first_line}</div></div>")
    else:
        parts.append("<p class='ok'>None — every acceptance criterion traces to at least one test.</p>")

    for prd_no, prd_title in sorted(result["prds"].items()):
        prd_acs = [a for a in acs if a.prd_no == prd_no]
        covered = sum(1 for a in prd_acs if a.status != "GAP")
        pct = round(100 * covered / len(prd_acs)) if prd_acs else 0
        parts.append(f"<h2>PRD {prd_no} — {e(prd_title)}</h2>")
        parts.append(f"<div class='barline'><span class='barwrap'>"
                     f"<span class='bar{' full' if pct == 100 else ''}' style='width:{pct}%'></span></span>"
                     f"{covered}/{len(prd_acs)} ACs covered ({pct}%)</div>")
        parts.append("<div class='tblwrap'><table><tr><th>AC</th><th>Title</th><th>Trace</th><th>Status</th></tr>")
        for a in prd_acs:
            cls, label, _ = CHIP[a.status]
            trace = ", ".join(a.evidence) if a.evidence else "—"
            parts.append(f"<tr><td>AC-{a.ac_id}</td><td>{e(a.title)}</td>"
                         f"<td class='trace'>{e(trace)}</td>"
                         f"<td><span class='chip {cls}'><span class='dot'></span>{label}</span></td></tr>")
        parts.append("</table></div>")

    parts.append("<h2>Reverse checks</h2><div class='tblwrap'><table>")
    parts.append("<tr><th>Check</th><th>Result</th></tr>")

    def row(name, items, ok_text):
        val = e(", ".join(map(str, items))) if items else f"<span class='ok'>{ok_text}</span>"
        parts.append(f"<tr><td>{name}</td><td>{val}</td></tr>")

    row("Decision-table rows no PRD claims", result["untraced_rows"], "none — all rows traced")
    row("Rows claimed by more than one PRD",
        [f"{c} (PRDs {', '.join(map(str, ps))})" for c, ps in result["cross_prd_dupes"]],
        "none — every row owned by exactly one PRD")
    row("Case ids referenced but not in any table",
        [f"{ac}: {c}" for ac, c in result["unknown_case_ids"]], "none")
    row("Product registry entries with no PRD trace", result["registry_no_prd"],
        "none — every product requirement is PRD-owned")
    row("Engineering-tier registry entries (no PRD trace expected)",
        result["engineering_no_prd"], "—")
    parts.append("</table></div>")

    parts.append("<footer>Generated by tools/prd_gap_analysis.py — analysis only, never gates. "
                 "Status reflects the most recent <code>mvn verify</code> Failsafe reports.</footer></main>")

    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(parts), encoding="utf-8")


def main():
    root = Path(__file__).resolve().parent.parent
    default_suite = root.parent / "freshslot"
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--prd-dir", type=Path, default=root / "docs/prd")
    p.add_argument("--tables", type=Path,
                   default=default_suite / "api-tests/src/test/resources/decision-tables")
    p.add_argument("--registry", type=Path, default=default_suite / "test-registry.yaml")
    p.add_argument("--reports", type=Path,
                   default=default_suite / "api-tests/target/failsafe-reports")
    p.add_argument("--out", type=Path, default=root / "dist/prd-gap-dashboard.html")
    args = p.parse_args()

    for path in (args.prd_dir, args.tables, args.registry, args.reports):
        if not path.exists():
            print(f"error: {path} does not exist", file=sys.stderr)
            return 2

    result = build(args)
    render(result, args.out, args.reports)

    acs = result["acs"]
    print(f"ACs analyzed : {len(acs)} across {len(result['prds'])} PRDs")
    print(f"Rows traced  : {result['traced_row_count']}/{result['total_rows']} decision-table rows")
    print(f"Gaps         : {len(result['gaps'])}")
    for ac in sorted(result["gaps"], key=lambda a: a.ac_id):
        print(f"  ⚠ AC-{ac.ac_id} ({ac.title}) — PRD {ac.prd_no}: no test coverage")
    for check in ("untraced_rows", "cross_prd_dupes", "unknown_case_ids", "registry_no_prd"):
        if result[check]:
            print(f"  ⚠ {check}: {result[check]}")
    print(f"Dashboard    : {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
