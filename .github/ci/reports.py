"""Require real JUnit results from each requested build and retain safe diagnostics."""
import argparse
from collections import Counter
import os
from pathlib import Path
import re
from xml.etree import ElementTree

parser = argparse.ArgumentParser()
parser.add_argument("--require-all", action="store_true", help="Fail if a test was skipped")
parser.add_argument("folders", nargs="+")
args = parser.parse_args()

out = Path("ci-reports")
out.mkdir(exist_ok=True)
revision = os.environ["GITHUB_SHA"]
lines = [f"Tested revision: {revision}", "", "| Build | Passed | Failed | Errors | Skipped |",
         "| --- | ---: | ---: | ---: | ---: |"]
failed = False
for folder in args.folders:
    totals = Counter()
    require_fsr = os.environ.get("SALTS_FSR_TEST_VULKAN") == "true" and folder != "versions/vulkanmod/build"
    exercised_fsr = False
    for xml in Path(folder, "test-results/test").glob("TEST-*.xml"):
        suite = ElementTree.parse(xml).getroot()
        if suite.get("name", "").endswith(".FsrVulkanTest"):
            exercised_fsr = int(suite.attrib["tests"]) > 0 and int(suite.attrib["skipped"]) == 0
            if re.search(r"Validation Error:|SYNC-HAZARD-|VUID-", "".join(suite.itertext())):
                print(f"Vulkan validation error in {xml}")
                failed = True
        totals.update({k: int(suite.attrib[k]) for k in ("tests", "failures", "errors", "skipped")})
    if require_fsr and not exercised_fsr:
        print(f"Required Vulkan FSR test did not run in {folder}")
        failed = True
    passed = totals["tests"] - totals["skipped"] - totals["failures"] - totals["errors"]
    failed |= passed <= 0 or bool(totals["errors"] or totals["failures"])
    failed |= args.require_all and totals["skipped"] > 0
    lines.append(f"| {folder} | {passed} | {totals['failures']} | {totals['errors']} | {totals['skipped']} |")

summary = "\n".join(lines) + "\n"
print(summary)
(out / "summary.txt").write_text(summary, encoding="utf-8")
with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
    stream.write(summary)

for pattern in ("**/test-results/test/TEST-*.xml", "**/crash-reports/*.txt", "**/hs_err_pid*.log"):
    for path in Path(".").glob(pattern):
        if path.is_symlink() or out in path.parents or path.stat().st_size > 4_000_000:
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        text = re.sub(r"(?im)^.*(?:authorization|password|access[_-]?token|api[_-]?key|secret|sessionid|bearer ).*$",
                      "[redacted]", text)
        text = re.sub(r"(?:gh[pousr]_|github_pat_)[A-Za-z0-9_]+", "[redacted]", text)
        dest = out / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(text, encoding="utf-8")

if failed:
    raise SystemExit("Expected passing JUnit results for each build. Check the job log and evidence.")
