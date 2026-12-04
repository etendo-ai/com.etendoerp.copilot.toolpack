import base64
import json
import os
import sys
import time
import urllib.parse
import urllib.request

MARGIN = 0.1


def env(name, default=""):
    return os.environ.get(name, default).strip()


HOST = env("SONAR_HOST_URL").rstrip("/")
TOKEN = env("SONAR_TOKEN")
PROJECT = env("PROJECT_KEY")
BRANCH = env("BRANCH")
PR_BASE = env("PR_BASE")
MAIN = env("MODULE_MAIN_BRANCH") or "main"
REPORT_TASK = env("REPORT_TASK")


def get(path, **params):
    url = f"{HOST}{path}?{urllib.parse.urlencode(params)}"
    req = urllib.request.Request(url)
    req.add_header("Authorization", "Basic " + base64.b64encode(f"{TOKEN}:".encode()).decode())
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.load(resp)


def summary(line):
    print(line)
    path = env("GITHUB_STEP_SUMMARY")
    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write(line + "\n")


def wait_ce_task():
    props = {}
    with open(REPORT_TASK, encoding="utf-8") as f:
        for raw in f:
            if "=" in raw:
                k, v = raw.rstrip("\n").split("=", 1)
                props[k] = v
    task_id = props.get("ceTaskId")
    if not task_id:
        return
    deadline = time.time() + 900
    while time.time() < deadline:
        status = get("/api/ce/task", id=task_id)["task"]["status"]
        if status == "SUCCESS":
            return
        if status in ("FAILED", "CANCELED"):
            summary(f"SonarQube background task {task_id} ended as {status}.")
            sys.exit(2)
        time.sleep(10)
    summary(f"SonarQube background task {task_id} did not finish in 15 min.")
    sys.exit(2)


def has_analyses(branch):
    try:
        return bool(get("/api/project_analyses/search", project=PROJECT, branch=branch, ps=1).get("analyses"))
    except Exception:
        return False


def coverage(branch):
    data = get("/api/measures/component", component=PROJECT, branch=branch, metricKeys="coverage")
    for m in data.get("component", {}).get("measures", []):
        if m.get("metric") == "coverage":
            return float(m["value"])
    return None


def main():
    if BRANCH == MAIN or BRANCH.startswith("release/"):
        summary(f"Coverage comparison skipped on `{BRANCH}`.")
        return 0
    wait_ce_task()
    candidates = [PR_BASE]
    if BRANCH.startswith(("feature/", "epic/")):
        candidates.append("develop")
    candidates.append(MAIN)
    seen = []
    for c in candidates:
        if c and c != BRANCH and c not in seen:
            seen.append(c)
    base = next((c for c in seen if has_analyses(c)), None)
    if not base:
        summary(f"No SonarQube analyses for {', '.join(seen)}: nothing to compare.")
        return 0
    current = coverage(BRANCH)
    previous = coverage(base)
    summary(f"Coverage `{BRANCH}`: {current}% · `{base}`: {previous}%")
    if current is None or previous is None:
        return 0
    if current < previous and (previous - current) > MARGIN:
        summary(f"Coverage ({current}%) is lower than {base} branch ({previous}%).")
        return 1
    summary("Coverage is OK.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
