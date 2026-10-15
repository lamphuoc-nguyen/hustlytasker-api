"""N68 D-CI-8 - bao cao sau buoc test cua CI: ngan sach Spring context + 10 lop test cham nhat.

Dung: python3 ci_test_report.py <build.log> <thu muc surefire-reports> <ngan sach context>

- So context da dung = so dong "Started <Lop> in N seconds" (Spring Boot in mot dong moi lan dung context).
  Vuot ngan sach => exit 1: co lop test moi de them context (mock/property rieng...) - xem TestContextHygieneTest.
- 10 lop cham nhat ghi vao job summary ($GITHUB_STEP_SUMMARY) moi luot, de suite cham dan thi thay som.
Khong co log/bao cao (build do truoc khi test chay) => chi ghi chu, khong lam do them.
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET


def main():
    log_path, reports_dir, budget = sys.argv[1], sys.argv[2], int(sys.argv[3])
    out = ["## Test report (N68)", ""]
    over_budget = False

    if os.path.exists(log_path):
        with open(log_path, encoding="utf-8", errors="replace") as f:
            starts = re.findall(r"Started (\w+) in ([0-9.]+) seconds", f.read())
        over_budget = len(starts) > budget
        out.append("**Spring contexts built: %d** (budget %d)%s" % (
            len(starts), budget, " - **OVER BUDGET**" if over_budget else ""))
        out.append("")
    else:
        out.append("_No build log - tests did not run._")

    rows = []
    for path in glob.glob(os.path.join(reports_dir, "TEST-*.xml")):
        try:
            suite = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        rows.append((float(suite.get("time") or 0), suite.get("name", "?").split(".")[-1], int(suite.get("tests") or 0)))
    if rows:
        rows.sort(reverse=True)
        out += ["| Slowest test classes | Time (s) | Tests |", "|---|---:|---:|"]
        out += ["| %s | %.1f | %d |" % (name, t, n) for t, name, n in rows[:10]]
        out.append("")
        out.append("%d classes, %.1f s total in test classes." % (len(rows), sum(r[0] for r in rows)))

    text = "\n".join(out) + "\n"
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write(text)
    print(text)
    if over_budget:
        print("::error::Spring context budget exceeded - see TestContextHygieneTest / CI_SPEED_CHECKLIST.md")
        sys.exit(1)


if __name__ == "__main__":
    main()
