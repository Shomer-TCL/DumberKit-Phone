"""Gate only three failed groups against one immutable, already built Phone QA artifact."""
import json
import os
import sys
import unittest
from pathlib import Path

BASE = "5e2dd52977738bed07beefc07e4bf46cb8514098"
RUN = 52427866318
BRANCH = "shulem-phone-contact-recents-dec29"
ARTIFACT = 18105434210
ZIP_DIGEST = "sha256:cfaedcf0c4132afe949d81034d6475204ad4ce8918b9a1805ade8fe6c2a63f3e"
SIZE = 53115546
GROUPS = ("features-debug", "public-details-joint", "message-key")
REMAINING = ("public-details-joint",)
PRIOR = 52434361469
PRIOR_HEAD = "95bf4afd677be4fffb60e102822c352d0cfcc913"
BUILD = "Build Phone QA APKs and fixtures once"
OLD_RETEST = "Pinned original APK / fake-line-only retest (not full QA)"
ORIGINAL_AGGREGATE = "Require all planned Phone QA groups"
PREFIX = "Pinned 5e companion retest / "
CURRENT_AGGREGATE = "Require exact retained Phone QA evidence"
ORIGINAL = {
    BUILD: (162187858678, "success"),
    OLD_RETEST: (162187861384, "skipped"),
    "Android 11 / missed-dead-process": (162190975219, "success"),
    "Android 11 / features-debug": (162190975230, "failure"),
    "Android 11 / missed-dismiss": (162190975235, "success"),
    "Android 11 / copies": (162190975251, "success"),
    "Android 11 / missed-history": (162190975265, "success"),
    "Android 11 / public-details-joint": (162190975271, "failure"),
    "Android 11 / features-release": (162190975274, "success"),
    "Android 11 / features-debug-fake-line": (162190975283, "success"),
    "Android 11 / message-key": (162190975289, "failure"),
    "Android 11 / smoke": (162190975314, "success"),
    ORIGINAL_AGGREGATE: (162199372734, "failure"),
}


def original(run, jobs, artifacts):
    assert (run["id"], run["head_sha"], run["head_branch"], run["path"], run["event"],
            run["status"], run["conclusion"], run["run_attempt"]) == (
                RUN, BASE, BRANCH, ".github/workflows/android-e2e.yml", "workflow_dispatch",
                "completed", "failure", 1), "original run identity/result changed"
    assert len(jobs) == len(ORIGINAL)
    actual = {}
    for job in jobs:
        assert job["run_id"] == RUN and job["head_sha"] == BASE and job["run_attempt"] == 1
        assert job["status"] == "completed" and job["name"] not in actual
        actual[job["name"]] = (job["id"], job["conclusion"])
    assert actual == ORIGINAL, "original job set/result/IDs changed"
    failures = {name.removeprefix("Android 11 / ") for name, (_, conclusion) in actual.items()
                if name.startswith("Android 11 / ") and conclusion == "failure"}
    assert failures == set(GROUPS)
    assert sum(name.startswith("Android 11 / ") and outcome == "success" for name, (_, outcome) in actual.items()) == 7
    assert len(artifacts) == 1
    artifact = artifacts[0]
    assert (artifact["id"], artifact["name"], artifact["size_in_bytes"], artifact["digest"], artifact["expired"]) == (
        ARTIFACT, "phone-e2e-inputs", SIZE, ZIP_DIGEST, False)
    owner = artifact["workflow_run"]
    assert (owner["id"], owner["head_sha"], owner["head_branch"]) == (RUN, BASE, BRANCH)
    print("Original exact build and seven native successes verified; only three recorded failed groups may retest.")


PRIOR_JOBS = {
    PREFIX + "public-details-joint": (162201584702, "failure"),
    PREFIX + "features-debug": (162201585244, "success"),
    PREFIX + "message-key": (162201585276, "success"),
    OLD_RETEST: (162201587157, "skipped"),
    BUILD: (162201587213, "skipped"),
    ORIGINAL_AGGREGATE: (162201587755, "skipped"),
    "Android 11 / ${{ matrix.group }}": (162201588056, "skipped"),
    CURRENT_AGGREGATE: (162203679612, "failure"),
}


def prior(run, jobs):
    assert (run["id"], run["head_sha"], run["head_branch"], run["path"], run["event"],
            run["status"], run["conclusion"], run["run_attempt"]) == (
        PRIOR, PRIOR_HEAD, BRANCH, ".github/workflows/android-e2e.yml", "workflow_dispatch",
        "completed", "failure", 1), "prior fixture-only retest identity changed"
    actual = {}
    assert len(jobs) == len(PRIOR_JOBS)
    for job in jobs:
        assert job["run_id"] == PRIOR and job["head_sha"] == PRIOR_HEAD and job["run_attempt"] == 1
        assert job["status"] == "completed" and job["name"] not in actual
        actual[job["name"]] = (job["id"], job["conclusion"])
    assert actual == PRIOR_JOBS, "prior retest exact IDs/outcomes changed"
    print("Prior pinned artifact features-debug and actual MessageKey successes verified; only public detail remains.")


def current(jobs, run, head, groups=GROUPS):
    latest = {}
    for job in jobs:
        assert job["run_id"] == run and job["head_sha"] == head
        name = job["name"]
        rank = (job["run_attempt"], job["id"])
        if name not in latest or rank > (latest[name]["run_attempt"], latest[name]["id"]):
            latest[name] = job
    expected = {PREFIX + group for group in groups}
    assert {name for name in latest if name.startswith(PREFIX)} == expected
    for name in expected:
        job = latest[name]
        assert job["status"] == "completed" and job["conclusion"] == "success", (name, job["status"], job["conclusion"])
    # No normal Gradle/native or historical retest path may have run in this mode.
    allowed_skipped = {BUILD, OLD_RETEST, ORIGINAL_AGGREGATE, "Android 11 / ${{ matrix.group }}"}
    assert BUILD in latest and latest[BUILD]["conclusion"] == "skipped"
    for name, job in latest.items():
        if name in expected or name == CURRENT_AGGREGATE:
            continue
        assert name in allowed_skipped and job["conclusion"] == "skipped", (name, job["conclusion"])
    print(f"All {len(groups)} exact retained-artifact native retests succeeded; normal build skipped.")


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
        artifact = dict(id=ARTIFACT, name="phone-e2e-inputs", size_in_bytes=SIZE,
                        digest=ZIP_DIGEST, expired=False,
                        workflow_run=dict(id=RUN, head_sha=BASE, head_branch=BRANCH))
        return run, rows, [artifact]

    def test_exact_original(self):
        original(*self.baseline())

    def test_wrong_group_identity_or_result_rejected(self):
        for field, bad in (("id", 1), ("conclusion", "success"), ("head_sha", "other")):
            run, rows, artifacts = self.baseline()
            next(row for row in rows if row["name"] == "Android 11 / message-key")[field] = bad
            with self.assertRaises(AssertionError):
                original(run, rows, artifacts)

    def test_wrong_artifact_rejected(self):
        run, rows, assets = self.baseline()
        assets[0]["digest"] = "sha256:wrong"
        with self.assertRaises(AssertionError):
            original(run, rows, assets)

    def retest(self):
        return [dict(name=PREFIX + group, id=i+1, conclusion="success", status="completed",
                     run_id=123, head_sha="fixture-only", run_attempt=1) for i, group in enumerate(GROUPS)] + [
                         dict(name=BUILD, id=10, conclusion="skipped", status="completed",
                              run_id=123, head_sha="fixture-only", run_attempt=1)]

    def test_current_three_success_no_build(self):
        current(self.retest(), 123, "fixture-only")

    def test_current_failure_missing_or_accidental_build_rejected(self):
        rows = self.retest()
        with self.assertRaises(AssertionError):
            current(rows[:-2] + rows[-1:], 123, "fixture-only")
        for name, bad in ((PREFIX + "message-key", "failure"), (BUILD, "success")):
            rows = self.retest()
            next(row for row in rows if row["name"] == name)["conclusion"] = bad
            with self.assertRaises(AssertionError):
                current(rows, 123, "fixture-only")

    def test_exact_prior_success_and_remaining_single_group(self):
        run = dict(id=PRIOR, head_sha=PRIOR_HEAD, head_branch=BRANCH, path=".github/workflows/android-e2e.yml",
                   event="workflow_dispatch", status="completed", conclusion="failure", run_attempt=1)
        rows = [dict(name=name, id=id, conclusion=outcome, status="completed", run_id=PRIOR,
                     head_sha=PRIOR_HEAD, run_attempt=1) for name, (id, outcome) in PRIOR_JOBS.items()]
        prior(run, rows)
        next(row for row in rows if row["name"] == PREFIX + "message-key")["conclusion"] = "failure"
        with self.assertRaises(AssertionError):
            prior(run, rows)
        current([row for row in self.retest() if row["name"] in (PREFIX + REMAINING[0], BUILD)],
                123, "fixture-only", REMAINING)
        with self.assertRaises(AssertionError):
            current(self.retest(), 123, "fixture-only", REMAINING)

    def test_latest_rerun_only_replaces_same_name(self):
        rows = self.retest()
        rows[0]["conclusion"] = "failure"
        current(rows + [dict(rows[0], run_attempt=2, id=100, conclusion="success")], 123, "fixture-only")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1] == "original":
        original(load(sys.argv[2]), jobs(sys.argv[3]), load(sys.argv[4])["artifacts"])
    elif sys.argv[1] == "prior":
        prior(load(sys.argv[2]), jobs(sys.argv[3]))
    elif sys.argv[1] == "current":
        groups = REMAINING if os.environ.get("PUBLIC_ONLY") == "true" else GROUPS
        current(jobs(sys.argv[2]), int(os.environ["GITHUB_RUN_ID"]), os.environ["GITHUB_SHA"], groups)
    else:
        raise AssertionError("unknown guard invocation")
