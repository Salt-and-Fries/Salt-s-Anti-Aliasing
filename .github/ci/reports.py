"""Require real JUnit results from each requested build and retain safe diagnostics."""
from collections import Counter
import os
from pathlib import Path
import re
import sys
from xml.etree import ElementTree

out = Path("ci-reports")
out.mkdir(exist_ok=True)
revision = os.environ["GITHUB_SHA"]
lines = [f"Tested revision: {revision}", "", "| Build | Passed | Failed | Errors | Skipped |",
         "| --- | ---: | ---: | ---: | ---: |"]
failed = False
for folder in sys.argv[1:]:
    totals = Counter()
    for xml in Path(folder, "test-results/test").glob("TEST-*.xml"):
        suite = ElementTree.parse(xml).getroot()
        totals.update({k: int(suite.attrib[k]) for k in ("tests", "failures", "errors", "skipped")})
    passed = totals["tests"] - totals["skipped"] - totals["failures"] - totals["errors"]
    failed |= passed <= 0 or bool(totals["errors"] or totals["failures"])
    lines.append(f"| {folder} | {passed} | {totals['failures']} | {totals['errors']} | {totals['skipped']} |")

summary = "\n".join(lines) + "\n"
print(summary)
(out / "summary.txt").write_text(summary)
with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as stream:
    stream.write(summary)

for pattern in ("**/test-results/test/TEST-*.xml", "**/crash-reports/*.txt", "**/hs_err_pid*.log"):
    for path in Path(".").glob(pattern):
        if path.is_symlink() or out in path.parents or path.stat().st_size > 4_000_000:
            continue
        text = path.read_text(errors="replace")
        text = re.sub(r"(?im)^.*(?:authorization|password|access[_-]?token|api[_-]?key|secret|sessionid|bearer ).*$",
                      "[redacted]", text)
        text = re.sub(r"(?:gh[pousr]_|github_pat_)[A-Za-z0-9_]+", "[redacted]", text)
        dest = out / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(text)

if failed:
    raise SystemExit("Expected passing JUnit results for each build. Check the job log and evidence.")
