import argparse
from collections import Counter
import json
import os
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("report", type=Path)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("--workspace", type=Path, default=Path.cwd())
    args = parser.parse_args()
    workspace = args.workspace.resolve()

    issues = ET.parse(args.report).findall("issue")
    if any(issue.get("id") == "LintError" for issue in issues):
        sys.exit("Android lint could not complete analysis. See the report and step log.")

    errors = Counter()
    for issue in issues:
        if issue.get("severity") not in ("Error", "Fatal"):
            continue
        location = issue.find("location")
        if location is None or not location.get("file"):
            sys.exit(f"Android lint reported an error without a location: {issue.get('id')}.")
        path = Path(location.attrib["file"])
        try:
            relative = (workspace / path).resolve().relative_to(workspace)
        except ValueError:
            sys.exit(f"Android lint reported an error outside the workspace: {issue.get('id')}.")
        errors[f"{relative.as_posix()}|{issue.attrib['id']}"] += 1

    allowed = Counter(json.loads(args.baseline.read_text(encoding="utf-8"))["error_counts"])
    new_errors = errors - allowed
    summary = (
        f"Android lint: {len(issues)} findings, {sum(errors.values())} errors or fatal findings. "
        f"{sum(new_errors.values())} exceeded the reviewed baseline. See the XML/HTML report."
    )
    print(summary)
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as output:
            print(summary, file=output)
    for key, count in sorted(new_errors.items()):
        path, rule = key.rsplit("|", 1)
        print(f"{path}: {count} additional {rule} issue(s)", file=sys.stderr)
    return bool(new_errors)


if __name__ == "__main__":
    sys.exit(main())
