"""Validate exact named native results, including successful prior jobs on a failed-job retry."""
import json
import os
import sys
import unittest
from pathlib import Path

BUILD = "Build Phone QA APKs and fixtures once"
NATIVE = "Android 11 / "
PARTIAL = ["features-debug", "features-debug-fake-line", "features-release"]
FULL = PARTIAL + ["smoke", "missed-dismiss", "missed-dead-process", "missed-history", "copies",
                  "public-details-joint", "message-key", "voicemail"]
SKIPPED_MATRIX = NATIVE + "${{ matrix.group }}"


def verify(jobs, plan, features_only, old_tag, run, head):
    expected = (PARTIAL if features_only else FULL) + (["features-old"] if old_tag else [])
    assert len(FULL) == 11 and plan == expected, (plan, expected)
    required = {BUILD, *(NATIVE + name for name in expected)}
    latest = {}
    for job in jobs:
        name = job["name"]
        if name != BUILD and not name.startswith(NATIVE):
            continue
        assert job["run_id"] == run and job["head_sha"] == head, "job belongs to another run/tree"
        rank = (job["run_attempt"], job["id"])
        if name not in latest or rank > (latest[name]["run_attempt"], latest[name]["id"]):
            latest[name] = job

    # A failed BUILD can create a placeholder skipped matrix job in a previous
    # attempt. Ignore that placeholder ONLY when a later build truly succeeded.
    skipped = latest.get(SKIPPED_MATRIX)
    build = latest.get(BUILD)
    if (skipped and build and skipped["run_attempt"] < build["run_attempt"] and
            skipped["status"] == "completed" and skipped["conclusion"] == "skipped"):
        del latest[SKIPPED_MATRIX]

    assert set(latest) == required, (set(latest), required)
    for name in sorted(required):
        job = latest[name]
        assert job["status"] == "completed" and job["conclusion"] == "success", (name, job["status"], job["conclusion"])
    print("Verified shared build and exact successful native groups:", ", ".join(expected))


class AggregateTests(unittest.TestCase):
    @staticmethod
    def job(name, conclusion="success", attempt=1, index=1):
        return dict(name=name, status="completed", conclusion=conclusion, run_attempt=attempt,
                    id=index, run_id=123, head_sha="test-head")

    def complete(self):
        return [self.job(BUILD)] + [self.job(NATIVE + n, index=i + 2) for i, n in enumerate(FULL)]

    def check(self, jobs, plan=FULL):
        verify(jobs, plan, False, "", 123, "test-head")

    def test_all_exact_success(self):
        self.check(self.complete())

    def test_build_failed_or_skipped_native_missing_or_extra_fail(self):
        for bad in ("failure", "skipped", "cancelled"):
            for name in (BUILD, NATIVE + FULL[-1]):
                rows = self.complete()
                next(row for row in rows if row["name"] == name)["conclusion"] = bad
                with self.assertRaises(AssertionError):
                    self.check(rows)
        with self.assertRaises(AssertionError):
            self.check(self.complete()[:-1])
        with self.assertRaises(AssertionError):
            self.check(self.complete() + [self.job(NATIVE + "unexpected")])

    def test_retry_replaces_failed_job_not_successful_prior_jobs(self):
        rows = self.complete()
        rows[-1]["conclusion"] = "failure"
        with self.assertRaises(AssertionError):
            self.check(rows)
        self.check(rows + [self.job(rows[-1]["name"], attempt=2, index=100)])

    def test_old_placeholder_only_if_newer_build(self):
        older = [self.job(BUILD, "failure"), self.job(SKIPPED_MATRIX, "skipped")]
        newer = [dict(row, run_attempt=2, id=row["id"] + 100) for row in self.complete()]
        self.check(older + newer)
        with self.assertRaises(AssertionError):
            self.check(self.complete() + [self.job(SKIPPED_MATRIX, "skipped")])

    def test_wrong_head_or_missing_plan_fail(self):
        rows = self.complete()
        rows[-1]["head_sha"] = "wrong"
        with self.assertRaises(AssertionError):
            self.check(rows)
        with self.assertRaises(AssertionError):
            self.check(self.complete(), FULL[:-1])


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]])
    else:
        pages = json.loads(Path(sys.argv[1]).read_text())
        verify([job for page in pages for job in page["jobs"]], json.loads(os.environ["PLAN"]),
               os.environ["FEATURES_ONLY"] == "true", os.environ["OLD_TAG"],
               int(os.environ["GITHUB_RUN_ID"]), os.environ["GITHUB_SHA"])
