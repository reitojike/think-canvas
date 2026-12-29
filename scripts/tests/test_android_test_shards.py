"""non-quarantined lane の分割数3 shard 計画・shard 検査・exact union 照合を検証する。"""
import argparse
from contextlib import redirect_stderr, redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/check-android-test-shards.py"
WORKFLOW = ROOT / ".github/workflows/android.yml"
spec = importlib.util.spec_from_file_location("shards", SCRIPT)
shards = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shards)

ENV = {"GITHUB_SHA": "abc123", "GITHUB_RUN_ID": "42", "GITHUB_RUN_ATTEMPT": "1"}


def document(identities, *, failures=0, device="_app_pixel9Api37DebugAndroidTest"):
    root = ET.Element("testsuites", tests=str(len(identities)), failures=str(failures), errors="0", skipped="0")
    suite = ET.SubElement(root, "testsuite", tests=str(len(identities)), failures=str(failures),
                          errors="0", skipped="0")
    properties = ET.SubElement(suite, "properties")
    ET.SubElement(properties, "property", name="device", value=device)
    for index, identity in enumerate(identities):
        cls, method = identity.split("#")
        case = ET.SubElement(suite, "testcase", classname=cls, name=method)
        if index < failures:
            ET.SubElement(case, "failure", message="boom")
    return root


def run(func, args):
    with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()) as stderr:
        try:
            func(args)
        except SystemExit as exc:
            return exc.code, stderr.getvalue()
    return 0, stderr.getvalue()


class ShardPlanTest(unittest.TestCase):
    def setUp(self):
        self.manifest = shards.SUITES.validate_manifest(shards.SUITES.DEFAULT_MANIFEST)
        self.plan = shards.shard_plan(self.manifest)

    def test_java_string_hash_matches_java(self):
        self.assertEqual(shards.java_string_hash(""), 0)
        self.assertEqual(shards.java_string_hash("hello"), 99162322)
        self.assertEqual(shards.java_string_hash("polygenelubricants"), -(1 << 31))

    def test_integer_min_value_hash_follows_java_math_abs(self):
        with patch.object(shards, "java_string_hash", return_value=-(1 << 31)):
            self.assertEqual(shards.runner_shard_index("a.B#c", 3), -2)
            self.assertEqual(shards.runner_shard_index("a.B#c", 2), 0)

    def test_three_shards_partition_exact_non_quarantined_lane(self):
        expected = shards.SUITES.receipt_payload(self.manifest, "non-quarantined")["expected"]
        quarantine = set(self.manifest["quarantine"]["expected"])
        planned = [shard["expected"] for shard in self.plan["shards"]]
        union = [identity for values in planned for identity in values]
        self.assertEqual(self.plan["shard_count"], 3)
        self.assertEqual(len(planned), 3)
        # 件数は固定せず、manifest の全分類から quarantine を除いた集合と照合する。
        derived = {identity for values in self.manifest["suites"].values() for identity in values} - quarantine
        self.assertGreater(len(derived), 0)
        self.assertEqual(len(union), len(derived))
        self.assertEqual(len(set(union)), len(derived))
        self.assertEqual(self.plan["expected_count"], len(derived))
        self.assertEqual(sorted(union), expected)
        self.assertFalse(set(union) & quarantine)
        self.assertTrue(all(values for values in planned))

    def test_plan_shards_follow_runner_formula_for_current_manifest(self):
        # 件数を固定しない。runner の割り当て式との一致は java_string_hash の既知値と、
        # CI の shard ごとの fresh XML と期待 identity の exact 照合で確かめる。
        expected = shards.SUITES.receipt_payload(self.manifest, "non-quarantined")["expected"]
        for shard in self.plan["shards"]:
            index = shard["shard_index"]
            members = sorted(i for i in expected if shards.runner_shard_index(i) == index)
            self.assertEqual(shard["expected"], members)
            self.assertEqual(shard["expected_count"], len(members))
        self.assertEqual(sum(shard["expected_count"] for shard in self.plan["shards"]), len(expected))

    def test_planning_rejects_partition_hole(self):
        with patch.object(shards, "runner_shard_index", return_value=-2):
            self.assertEqual(run(lambda _: shards.shard_plan(self.manifest), None)[0], 1)


class WorkflowShardConfigurationTest(unittest.TestCase):
    def setUp(self):
        self.text = WORKFLOW.read_text(encoding="utf-8")

    def job(self, name):
        match = re.search(rf"^  {re.escape(name)}:\n(.*?)(?=^  [a-z][a-z-]*:\n|\Z)", self.text, re.M | re.S)
        self.assertIsNotNone(match, name)
        return match.group(1)

    def test_shard_job_runs_three_runner_shards_without_quarantine(self):
        job = self.job("managed-device-shard")
        self.assertEqual(re.findall(r"- shard_index: (\d+)", job), ["0", "1", "2"])
        self.assertIn("SHARD_COUNT: '3'", job)
        self.assertIn("numShards=$SHARD_COUNT", job)
        self.assertIn("shardIndex=$SHARD_INDEX", job)
        self.assertIn("notAnnotation=androidx.test.filters.FlakyTest", job)
        self.assertNotIn("testInstrumentationRunnerArguments.annotation=", job)
        self.assertIn("name: android-17-gmd-non-quarantined-shard-${{ matrix.shard_index }}-of-3-attempt-${{ github.run_attempt }}", job)
        self.assertIn("if-no-files-found: error", job)
        self.assertNotIn("event_name == 'push'", job)

    def test_aggregate_is_required_on_pull_request_and_main(self):
        self.assertRegex(self.text, r"(?m)^  pull_request:\s*$")
        job = self.job("managed-device")
        self.assertIn("needs: [managed-device-shard]", job)
        self.assertIn("always() && !cancelled()", job)
        self.assertIn("verify-union", job)
        self.assertIn("--shard-count 3", job)
        self.assertIn("pattern: android-17-gmd-non-quarantined-shard-*-of-3-attempt-*", job)
        self.assertNotIn("continue-on-error: true", job)
        self.assertIn("name: android-17-gmd-non-quarantined-verification-attempt-${{ github.run_attempt }}", job)
        self.assertNotIn("event_name == 'push'", job)

    def test_no_separate_smoke_lane_runs_in_parallel(self):
        self.assertNotIn("managed-device-smoke", self.text)
        self.assertNotIn("annotation=com.thinkcanvas.test.PrSmoke", self.text)


class ShardVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        env = patch.dict(os.environ, ENV)
        env.start()
        self.addCleanup(env.stop)
        self.plan = shards.shard_plan(shards.SUITES.validate_manifest(shards.SUITES.DEFAULT_MANIFEST))
        self.artifacts = self.root / "artifacts"

    def expected(self, index):
        return self.plan["shards"][index]["expected"]

    def inspect(self, index, identities, *, failures=0, stale=False, count=3, zero_dir=False):
        shard_root = self.root / f"shard-{index}"
        results = shard_root / "results"
        xml = results / shards.EXPECTED_XML_RELPATH
        xml.parent.mkdir(parents=True, exist_ok=True)
        if not zero_dir:
            ET.ElementTree(document(identities, failures=failures)).write(xml, encoding="utf-8", xml_declaration=True)
            os.utime(xml, (99 if stale else 101, 99 if stale else 101))
        (shard_root / "started").write_text("100", encoding="utf-8")
        (shard_root / "finished").write_text("160", encoding="utf-8")
        metadata = shard_root / "shard-metadata.json"
        args = argparse.Namespace(manifest=shards.SUITES.DEFAULT_MANIFEST, shard_index=index, shard_count=count,
                                  started_at=shard_root / "started", finished_at=shard_root / "finished",
                                  gmd_outcome="success", results_dir=results, metadata_out=metadata)
        code, stderr = run(shards.command_inspect_shard, args)
        payload = json.loads(metadata.read_text(encoding="utf-8")) if metadata.exists() else None
        return code, stderr, payload, shard_root

    def stage(self, index, shard_root):
        meta = json.loads((shard_root / "shard-metadata.json").read_text(encoding="utf-8"))
        target = self.artifacts / shards.artifact_name(index, meta["run_attempt"])
        (target / "xml").mkdir(parents=True)
        (target / "shard-metadata.json").write_text(
            (shard_root / "shard-metadata.json").read_text(encoding="utf-8"), encoding="utf-8")
        source = shard_root / "results" / shards.EXPECTED_XML_RELPATH
        destination = target / "xml" / shards.EXPECTED_XML_RELPATH
        destination.parent.mkdir(parents=True)
        destination.write_bytes(source.read_bytes())

    def verify(self, *, job_result="success", sha="abc123", run_id="42", run_attempt="1"):
        out = self.root / "verification.json"
        args = argparse.Namespace(manifest=shards.SUITES.DEFAULT_MANIFEST, shard_count=3,
                                  artifacts_dir=self.artifacts, expected_sha=sha, expected_run_id=run_id,
                                  expected_run_attempt=run_attempt, shard_job_result=job_result,
                                  verification_out=out, summary_out=self.root / "summary.md")
        code, stderr = run(shards.command_verify_union, args)
        return code, stderr, json.loads(out.read_text(encoding="utf-8"))

    def stage_all(self, overrides=None, *, attempts=("1", "1", "1")):
        overrides = overrides or {}
        for index in range(3):
            with patch.dict(os.environ, {"GITHUB_RUN_ATTEMPT": attempts[index]}):
                code, _, _, shard_root = self.inspect(index, overrides.get(index, self.expected(index)))
            self.assertEqual(code, 0)
            self.stage(index, shard_root)

    def change_metadata(self, index, **changes):
        path = max(self.artifacts.glob(f"{shards.ARTIFACT_PREFIX}{index}-of-3-attempt-*"),
                   key=lambda p: int(p.name.rsplit("-", 1)[-1])) / "shard-metadata.json"
        meta = json.loads(path.read_text(encoding="utf-8"))
        meta.update(changes)
        path.write_text(json.dumps(meta), encoding="utf-8")

    def test_exact_shard_passes(self):
        code, _, payload, _ = self.inspect(0, self.expected(0))
        self.assertEqual((code, payload["shard_status"], payload["tests"]), (0, "valid", len(self.expected(0))))
        self.assertEqual(payload["gmd_duration_seconds"], 60)

    def test_zero_test_shard_is_harness_invalid(self):
        code, stderr, payload, _ = self.inspect(0, [])
        self.assertEqual((code, payload["shard_status"]), (1, "infra-invalid"))
        self.assertIn("ANDROID_TEST_SHARD_ZERO_TESTS", stderr)

    def test_missing_xml_is_harness_invalid(self):
        code, stderr, payload, _ = self.inspect(0, [], zero_dir=True)
        self.assertEqual((code, payload["shard_status"]), (1, "infra-invalid"))
        self.assertIn("ANDROID_TEST_SUITE_FRESH_XML_REQUIRED", stderr)

    def test_stale_xml_is_harness_invalid(self):
        code, stderr, _, _ = self.inspect(0, self.expected(0), stale=True)
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_FRESH_XML_REQUIRED", stderr)

    def test_unsharded_full_lane_in_one_shard_is_rejected(self):
        everything = [identity for shard in self.plan["shards"] for identity in shard["expected"]]
        code, stderr, payload, _ = self.inspect(0, everything)
        self.assertEqual((code, payload["shard_status"]), (1, "infra-invalid"))
        self.assertIn("ANDROID_TEST_SHARD_INVENTORY_MISMATCH", stderr)

    def test_quarantine_identity_in_shard_is_rejected(self):
        quarantine = self.plan_quarantine()
        code, stderr, payload, _ = self.inspect(0, [*self.expected(0), quarantine])
        self.assertEqual(code, 1)
        self.assertIn(quarantine, payload["unexpected"])
        self.assertIn("ANDROID_TEST_SHARD_INVENTORY_MISMATCH", stderr)

    def test_missing_identity_in_shard_is_rejected(self):
        code, stderr, payload, _ = self.inspect(1, self.expected(1)[1:])
        self.assertEqual(code, 1)
        self.assertEqual(payload["missing"], self.expected(1)[:1])

    def test_test_failure_is_valid_red(self):
        code, stderr, payload, _ = self.inspect(2, self.expected(2), failures=1)
        self.assertEqual((code, payload["shard_status"], payload["failures"]), (1, "valid-red", 1))
        self.assertIn("ANDROID_TEST_SUITE_TEST_FAILURE", stderr)

    def test_other_shard_count_is_rejected(self):
        self.assertEqual(self.inspect(0, self.expected(0), count=4)[0], 1)

    def test_union_passes_with_exact_non_quarantined_lane(self):
        self.stage_all()
        code, _, report = self.verify()
        self.assertEqual((code, report["sample_status"], report["exact_union_match"], report["tests"]),
                         (0, "valid", True, self.plan["expected_count"]))
        self.assertEqual([shard["tests"] for shard in report["shards"]],
                         [shard["expected_count"] for shard in self.plan["shards"]])
        self.assertFalse(report["duplicate"] or report["missing"] or report["unexpected"])

    def test_union_rejects_missing_shard(self):
        for index in (0, 1):
            self.stage(index, self.inspect(index, self.expected(index))[3])
        code, stderr, report = self.verify()
        self.assertEqual((code, report["sample_status"], report["exact_union_match"]), (1, "infra-invalid", False))
        self.assertIn("ANDROID_TEST_SHARD_METADATA_MISSING", stderr)

    def test_union_rejects_cross_shard_duplicate(self):
        self.stage_all()
        # metadata と XML の両方に他 shard の identity を足して、shard 計画との不一致を確認する。
        target = self.artifacts / shards.artifact_name(0, "1")
        identities = [*self.expected(0), self.expected(1)[0]]
        ET.ElementTree(document(identities)).write(target / "xml" / shards.EXPECTED_XML_RELPATH,
                                                   encoding="utf-8", xml_declaration=True)
        meta_path = target / "shard-metadata.json"
        meta = json.loads(meta_path.read_text(encoding="utf-8"))
        meta["observed"] = sorted(identities)
        meta_path.write_text(json.dumps(meta), encoding="utf-8")
        code, stderr, report = self.verify()
        self.assertEqual((code, report["exact_union_match"]), (1, False))
        self.assertIn("ANDROID_TEST_SHARD_INVENTORY_MISMATCH", stderr)

    def test_union_rejects_observed_drift(self):
        self.stage_all()
        meta_path = self.artifacts / shards.artifact_name(2, "1") / "shard-metadata.json"
        meta = json.loads(meta_path.read_text(encoding="utf-8"))
        meta["observed"] = meta["observed"][1:]
        meta_path.write_text(json.dumps(meta), encoding="utf-8")
        code, stderr, _ = self.verify()
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SHARD_OBSERVED_DRIFT", stderr)

    def test_union_accepts_prior_attempt_shard_from_same_sha_and_run(self):
        self.stage_all(attempts=("2", "1", "2"))
        code, _, report = self.verify(run_attempt="2")
        self.assertEqual((code, report["sample_status"], report["exact_union_match"], report["tests"]),
                         (0, "valid", True, self.plan["expected_count"]))
        self.assertEqual(report["run_attempt"], "2")
        self.assertEqual([shard["run_attempt"] for shard in report["shards"]], ["2", "1", "2"])
        summary = (self.root / "summary.md").read_text(encoding="utf-8")
        self.assertIn("| run_attempt |", summary)
        self.assertIn("| 2/3 | `valid` | `success` | 1 |", summary)

    def stage_attempt(self, index, attempt, *, failures=0):
        with patch.dict(os.environ, {"GITHUB_RUN_ATTEMPT": str(attempt)}):
            _, _, _, root = self.inspect(index, self.expected(index), failures=failures)
        self.stage(index, root)

    def test_union_selects_new_success_over_old_failure(self):
        self.stage_attempt(0, 1)
        self.stage_attempt(1, 1, failures=1)
        self.stage_attempt(2, 1)
        self.stage_attempt(1, 2)
        code, _, report = self.verify(run_attempt="2")
        self.assertEqual((code, report["exact_union_match"], report["tests"], report["failures"]),
                         (0, True, self.plan["expected_count"], 0))
        self.assertEqual([shard["run_attempt"] for shard in report["shards"]], ["1", "2", "1"])

    def test_union_selects_numerically_latest_failure_not_old_success(self):
        self.stage_all(attempts=("1", "2", "1"))
        self.stage_attempt(1, 10, failures=1)
        code, stderr, report = self.verify(run_attempt="10")
        self.assertEqual((code, report["exact_union_match"], report["failures"]), (1, True, 1))
        self.assertIn("ANDROID_TEST_SUITE_TEST_FAILURE", stderr)
        self.assertEqual(report["shards"][1]["run_attempt"], "10")

    def test_union_never_falls_back_if_latest_metadata_missing(self):
        self.stage_all()
        self.stage_attempt(1, 2)
        path = self.artifacts / shards.artifact_name(1, 2) / "shard-metadata.json"
        for contents in ("{broken", None):
            with self.subTest(contents=contents):
                if contents is None:
                    path.unlink()
                else:
                    path.write_text(contents, encoding="utf-8")
                code, stderr, report = self.verify(run_attempt="2")
                self.assertEqual((code, report["exact_union_match"]), (1, False))
                self.assertEqual(report["shards"][1]["run_attempt"], "2")
                self.assertIn("ANDROID_TEST_SHARD_METADATA_MISSING", stderr)

    def test_union_never_falls_back_if_latest_xml_missing(self):
        self.stage_all()
        self.stage_attempt(1, 2)
        (self.artifacts / shards.artifact_name(1, 2) / "xml" / shards.EXPECTED_XML_RELPATH).unlink()
        code, stderr, report = self.verify(run_attempt="2")
        self.assertEqual((code, report["exact_union_match"]), (1, False))
        self.assertIn("ANDROID_TEST_SUITE_FRESH_XML_REQUIRED", stderr)

    def test_union_rejects_latest_mismatched_provenance_without_fallback(self):
        self.stage_all()
        self.stage_attempt(1, 2)
        for changes in ({"sha": "other"}, {"run_id": "43"}, {"run_attempt": "1"},
                        {"shard_index": 2}, {"run_attempt": None}):
            with self.subTest(changes=changes):
                self.change_metadata(1, sha="abc123", run_id="42", shard_index=1, run_attempt="2")
                self.change_metadata(1, **changes)
                code, _, report = self.verify(run_attempt="2")
                self.assertEqual((code, report["exact_union_match"]), (1, False))
                self.assertEqual(report["shards"][1]["run_attempt"], "2")

    def test_union_rejects_future_or_malformed_artifact_names(self):
        self.stage_all()
        for name in (shards.artifact_name(1, 3), shards.artifact_name(1, "bad"),
                     shards.artifact_name(1, "01"), shards.artifact_name(3, 1)):
            with self.subTest(name=name):
                path = self.artifacts / name
                path.mkdir()
                code, stderr, report = self.verify(run_attempt="2")
                self.assertEqual((code, report["exact_union_match"]), (1, False))
                self.assertIn("ANDROID_TEST_SHARD_ARTIFACT_NAME_INVALID", stderr)
                path.rmdir()

    def test_union_cannot_pass_if_current_shard_upload_failed(self):
        self.stage_all()
        code, stderr, _ = self.verify(run_attempt="2", job_result="failure")
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SHARD_JOB_FAILED", stderr)

    def test_union_rejects_other_sha_in_prior_attempt(self):
        self.stage_all(attempts=("2", "1", "2"))
        self.change_metadata(1, sha="other")
        code, stderr, report = self.verify(run_attempt="2")
        self.assertEqual((code, report["sample_status"], report["exact_union_match"]), (1, "infra-invalid", False))
        self.assertIn("ANDROID_TEST_SHARD_RUN_MISMATCH", stderr)
        self.assertEqual(report["shards"][1]["reason"], "ANDROID_TEST_SHARD_RUN_MISMATCH")

    def test_union_rejects_other_run_id_in_prior_attempt(self):
        self.stage_all(attempts=("2", "1", "2"))
        self.change_metadata(1, run_id="43")
        code, stderr, report = self.verify(run_attempt="2")
        self.assertEqual((code, report["sample_status"], report["exact_union_match"]), (1, "infra-invalid", False))
        self.assertIn("ANDROID_TEST_SHARD_RUN_MISMATCH", stderr)

    def test_union_rejects_future_and_invalid_attempts(self):
        self.stage_all(attempts=("2", "1", "2"))
        for attempt in ("3", "0", "-1", "01", "x", "", None):
            with self.subTest(attempt=attempt):
                self.change_metadata(1, run_attempt=attempt)
                code, stderr, report = self.verify(run_attempt="2")
                self.assertEqual((code, report["sample_status"], report["exact_union_match"]),
                                 (1, "infra-invalid", False))
                self.assertIn("ANDROID_TEST_SHARD_RUN_MISMATCH", stderr)

    def test_union_rejects_invalid_current_attempt(self):
        self.stage_all()
        code, stderr, report = self.verify(run_attempt="0")
        self.assertEqual((code, report["sample_status"], report["exact_union_match"]), (1, "infra-invalid", False))
        self.assertIn("ANDROID_TEST_SHARD_ARTIFACT_NAME_INVALID", stderr)

    def test_union_rejects_other_sha(self):
        self.stage_all()
        code, stderr, report = self.verify(sha="other")
        self.assertEqual((code, report["sample_status"]), (1, "infra-invalid"))
        self.assertIn("ANDROID_TEST_SHARD_RUN_MISMATCH", stderr)

    def test_union_keeps_test_failure_red(self):
        for index in range(3):
            code, _, _, shard_root = self.inspect(index, self.expected(index), failures=1 if index == 1 else 0)
            self.stage(index, shard_root)
        code, stderr, report = self.verify(job_result="failure")
        self.assertEqual((code, report["sample_status"], report["failures"]), (1, "valid", 1))
        self.assertIn("ANDROID_TEST_SUITE_TEST_FAILURE", stderr)

    def test_union_keeps_prior_attempt_test_failure_red(self):
        for index in range(3):
            with patch.dict(os.environ, {"GITHUB_RUN_ATTEMPT": "1" if index == 1 else "2"}):
                _, _, _, shard_root = self.inspect(index, self.expected(index), failures=1 if index == 1 else 0)
            self.stage(index, shard_root)
        code, stderr, report = self.verify(run_attempt="2")
        self.assertEqual((code, report["exact_union_match"], report["failures"]), (1, True, 1))
        self.assertIn("ANDROID_TEST_SUITE_TEST_FAILURE", stderr)

    def test_union_rejects_failed_shard_job_result(self):
        self.stage_all()
        code, stderr, _ = self.verify(job_result="failure")
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SHARD_JOB_FAILED", stderr)

    def plan_quarantine(self):
        manifest = shards.SUITES.validate_manifest(shards.SUITES.DEFAULT_MANIFEST)
        return manifest["quarantine"]["expected"][0]


if __name__ == "__main__":
    unittest.main()
