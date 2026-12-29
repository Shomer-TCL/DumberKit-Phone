"""Verify one fixture-only Messages-key retest using the exact 0.1.14 QA inputs."""
import json
import os
import sys
import unittest
from pathlib import Path

BASE = "496dffd8c99334df2262d852bc93d3f8cc601e8b"
RUN = 52576826388
BRANCH = "shulem-phone-handoff-no-flicker-dec29"
ARTIFACT = 18169915284
ZIP_DIGEST = "sha256:b3d830a992366a72d8ab264d1364bccd44b454c6166b62d344d1800e58033fb2"
SIZE = 53149441
BUILD = "Build Phone QA APKs and fixtures once"
GROUP = "Android 11 / "
AGGREGATE = "Require all planned Phone QA groups"
RETEST = "Pinned 0.1.14 native retest / message-key"
FINAL = "Require exact retained 0.1.14 handoff QA evidence"
ORIGINAL = {
    BUILD: (162683111679, "success"),
    GROUP + "features-debug-fake-line": (162686037255, "success"),
    GROUP + "missed-history": (162686037334, "success"),
    GROUP + "message-key": (162686037351, "failure"),
    GROUP + "smoke": (162686037396, "success"),
    GROUP + "features-debug": (162686037400, "success"),
    GROUP + "missed-dismiss": (162686037408, "success"),
    GROUP + "copies": (162686037412, "success"),
    GROUP + "features-release": (162686037421, "success"),
    GROUP + "public-details-joint": (162686037452, "success"),
    GROUP + "missed-dead-process": (162686037483, "success"),
    "Pinned original APK / fake-line-only retest (not full QA)": (162683114959, "skipped"),
    "Pinned 5e companion retest / ${{ matrix.group }}": (162683115172, "skipped"),
    "Require exact retained Phone QA evidence": (162683115221, "skipped"),
}
SKIPPED = {
    BUILD, AGGREGATE, "Android 11 / ${{ matrix.group }}",
    "Pinned original APK / fake-line-only retest (not full QA)",
    "Pinned 5e companion retest / ${{ matrix.group }}",
    "Require exact retained Phone QA evidence",
}


def original(run, jobs, artifacts):
    assert (run["id"], run["head_sha"], run["head_branch"], run["path"], run["event"],
            run["status"], run["conclusion"], run["run_attempt"]) == (
        RUN, BASE, BRANCH, ".github/workflows/android-e2e.yml", "workflow_dispatch",
        "completed", "failure", 1), "original run identity/outcome changed or not completed"
    actual = {}
    for job in jobs:
        assert job["run_id"] == RUN and job["head_sha"] == BASE and job["run_attempt"] == 1
        assert job["status"] == "completed" and job["name"] not in actual
        actual[job["name"]] = (job["id"], job["conclusion"])
    assert actual.pop(AGGREGATE)[1] == "failure"
    assert actual == ORIGINAL, "original exact named build and native job IDs/outcomes changed"
    assert sum(name.startswith(GROUP) and outcome == "success" for name, (_, outcome) in actual.items()) == 9
    assert [name for name, (_, outcome) in actual.items() if outcome == "failure"] == [GROUP + "message-key"]
    assert len(artifacts) == 1
    artifact = artifacts[0]
    assert (artifact["id"], artifact["name"], artifact["size_in_bytes"], artifact["digest"], artifact["expired"]) == (
        ARTIFACT, "phone-e2e-inputs", SIZE, ZIP_DIGEST, False)
    owner = artifact["workflow_run"]
    assert (owner["id"], owner["head_sha"], owner["head_branch"]) == (RUN, BASE, BRANCH)
    print("Exact original successful build, nine native successes and only Message-key failure verified.")


def current(jobs, run, head):
    latest = {}
    for job in jobs:
        assert job["run_id"] == run and job["head_sha"] == head
        name = job["name"]
        rank = (job["run_attempt"], job["id"])
        if name not in latest or rank > (latest[name]["run_attempt"], latest[name]["id"]):
            latest[name] = job
    assert BUILD in latest and latest[BUILD]["conclusion"] == "skipped"
    target = latest[RETEST]
    assert target["status"] == "completed" and target["conclusion"] == "success"
    for name, job in latest.items():
        if name in {RETEST, FINAL}:
            continue
        assert name in SKIPPED and job["status"] == "completed" and job["conclusion"] == "skipped", (name, job["conclusion"])
    print("Exact retained Message-key retest succeeded. No Gradle or other native group ran.")


def load(path):
    return json.loads(Path(path).read_text())


def jobs(path):
    return [job for page in load(path) for job in page["jobs"]]


class GuardTest(unittest.TestCase):
    def baseline(self):
        run = dict(id=RUN, head_sha=BASE, head_branch=BRANCH, path=".github/workflows/android-e2e.yml",
                   event="workflow_dispatch", status="completed", conclusion="failure", run_attempt=1)
        rows = [dict(name=name, id=id, conclusion=outcome, status="completed", run_id=RUN,
                     head_sha=BASE, run_attempt=1) for name, (id, outcome) in ORIGINAL.items()]
        rows.append(dict(rows[0], name=AGGREGATE, id=999, conclusion="failure"))
        artifact = dict(id=ARTIFACT, name="phone-e2e-inputs", size_in_bytes=SIZE,
                        digest=ZIP_DIGEST, expired=False,
                        workflow_run=dict(id=RUN, head_sha=BASE, head_branch=BRANCH))
        return run, rows, [artifact]

    def test_exact_original_and_only_message_failed(self):
        original(*self.baseline())
        for name, outcome in ((GROUP + "copies", "failure"), (GROUP + "message-key", "success"), (BUILD, "failure")):
            run, rows, artifacts = self.baseline()
            next(row for row in rows if row["name"] == name)["conclusion"] = outcome
            with self.assertRaises(AssertionError):
                original(run, rows, artifacts)

    def test_wrong_source_or_artifact_or_missing_group_rejected(self):
        run, rows, artifacts = self.baseline()
        artifacts[0]["digest"] = "wrong"
        with self.assertRaises(AssertionError):
            original(run, rows, artifacts)
        run, rows, artifacts = self.baseline()
        rows[0]["head_sha"] = "wrong"
        with self.assertRaises(AssertionError):
            original(run, rows, artifacts)
        run, rows, artifacts = self.baseline()
        rows.pop(1)
        with self.assertRaises(AssertionError):
            original(run, rows, artifacts)

    def test_current_no_build_and_exact_single_group(self):
        def row(name, result):
            return dict(name=name, status="completed", conclusion=result, run_id=123,
                        head_sha="fixture", run_attempt=1, id=1)
        rows = [row(BUILD, "skipped"), row(RETEST, "success"), row(AGGREGATE, "skipped")]
        current(rows, 123, "fixture")
        with self.assertRaises(AssertionError):
            current(rows + [row(GROUP + "smoke", "success")], 123, "fixture")
        with self.assertRaises(AssertionError):
            current([row(BUILD, "success"), row(RETEST, "success")], 123, "fixture")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1] == "original":
        original(load(sys.argv[2]), jobs(sys.argv[3]), load(sys.argv[4])["artifacts"])
    elif sys.argv[1] == "current":
        current(jobs(sys.argv[2]), int(os.environ["GITHUB_RUN_ID"]), os.environ["GITHUB_SHA"])
    else:
        raise SystemExit("unknown proof mode")
