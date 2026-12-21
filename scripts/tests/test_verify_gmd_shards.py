"""GMD シャーディング実験スクリプトの plan / inspect-shard / verify-union / summarize-jobs を検証する。"""
import argparse
from contextlib import redirect_stderr, redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

SHARDS_SCRIPT = Path(__file__).resolve().parents[1] / "verify-gmd-shards.py"
spec = importlib.util.spec_from_file_location("verify_gmd_shards", SHARDS_SCRIPT)
shards = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shards)


def build_xml(identities, *, failures=0, errors=0, skipped=0, device="_app_pixel9Api37DebugAndroidTest", time_val="12.5"):
    root = ET.Element(
        "testsuites",
        tests=str(len(identities)),
        failures=str(failures),
        errors=str(errors),
        skipped=str(skipped),
    )
    suite = ET.SubElement(
        root,
        "testsuite",
        tests=str(len(identities)),
        failures=str(failures),
        errors=str(errors),
        skipped=str(skipped),
        time=time_val,
    )
    props = ET.SubElement(suite, "properties")
    ET.SubElement(props, "property", name="device", value=device)
    for idx, identity in enumerate(identities):
        cls, method = identity.split("#", 1)
        case = ET.SubElement(suite, "testcase", classname=cls, name=method)
        if idx < failures:
            ET.SubElement(case, "failure", message="boom")
        elif idx < failures + errors:
            ET.SubElement(case, "error", message="err")
        elif idx < failures + errors + skipped:
            ET.SubElement(case, "skipped")
    return root


class GmdShardingContractTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.manifest = shards.SUITES.validate_manifest(shards.SUITES.DEFAULT_MANIFEST)
        self.expected_275 = shards.SUITES.receipt_payload(self.manifest, "non-quarantined")["expected"]
        self.assertEqual(len(self.expected_275), 275)

    def _run(self, func, args):
        stdout, stderr = io.StringIO(), io.StringIO()
        code = 0
        with redirect_stdout(stdout), redirect_stderr(stderr):
            try:
                func(args)
            except SystemExit as exc:
                code = exc.code
        return code, stdout.getvalue(), stderr.getvalue()

    def _write_shard_artifact(
        self,
        artifacts_dir: Path,
        shard_index: int,
        shard_count: int,
        identities: list[str],
        *,
        sharding_mode="runner_args",
        failures=0,
        errors=0,
        skipped=0,
        device="_app_pixel9Api37DebugAndroidTest",
        sha="abc123",
        run_id="999",
        run_attempt="1",
        shard_integrity_status=None,
        gmd_outcome=None,
        tamper_metadata_observed=None,
    ):
        shard_dir = artifacts_dir / f"android-17-gmd-shard-{shard_index}-of-{shard_count}"
        xml_path = shard_dir / "xml" / shards.EXPECTED_XML_RELPATH
        xml_path.parent.mkdir(parents=True, exist_ok=True)
        root = build_xml(identities, failures=failures, errors=errors, skipped=skipped, device=device)
        ET.ElementTree(root).write(xml_path, encoding="utf-8", xml_declaration=True)

        if shard_integrity_status is None:
            shard_integrity_status = "valid_subset_red" if (failures or errors) else "valid_subset"
        if gmd_outcome is None:
            gmd_outcome = "failure" if (failures or errors) else "success"

        meta = {
            "schema_version": 1,
            "lane": "non-quarantined",
            "shard_index": shard_index,
            "shard_count": shard_count,
            "sharding_mode": sharding_mode,
            "gmd_outcome": gmd_outcome,
            "started_at": 100,
            "finished_at": 400 + shard_index * 10,
            "gmd_duration_seconds": 300 + shard_index * 10,
            "job_started_at": 50,
            "job_elapsed_seconds": 350 + shard_index * 10,
            "sha": sha,
            "run_id": run_id,
            "run_attempt": run_attempt,
            "union_verified": False,
            "shard_integrity_status": shard_integrity_status,
            "reason": "ok",
            "tests": len(identities),
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "xml_time_seconds": 12.5,
            "observed": sorted(tamper_metadata_observed if tamper_metadata_observed is not None else identities),
        }
        (shard_dir / "shard-metadata.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
        return shard_dir

    def test_plan_resolution_pr_and_dispatch(self):
        self.assertEqual(
            shards.resolve_plan_config("pull_request", "opened", "", [], "", ""),
            (2, "runner_args"),
        )
        self.assertEqual(
            shards.resolve_plan_config("pull_request", "labeled", "gmd-shards:3", [], "", ""),
            (3, "runner_args"),
        )
        self.assertEqual(
            shards.resolve_plan_config("pull_request", "labeled", "gmd-shards:4-class", [], "", ""),
            (4, "class_partition"),
        )
        self.assertEqual(
            shards.resolve_plan_config("pull_request", "synchronize", "", ["gmd-shards:4"], "", ""),
            (4, "runner_args"),
        )
        self.assertEqual(
            shards.resolve_plan_config("workflow_dispatch", "", "", [], "3", "class_partition"),
            (3, "class_partition"),
        )
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            shards.resolve_plan_config("pull_request", "synchronize", "", ["gmd-shards:2", "gmd-shards:3"], "", "")

    def test_class_partitions_cover_exact_275_for_2_3_4(self):
        expected_classes = sorted({item.split("#", 1)[0] for item in self.expected_275})
        for shard_count in (2, 3, 4):
            with self.subTest(shard_count=shard_count):
                parts = shards.build_class_partitions(self.expected_275, shard_count)
                self.assertEqual(len(parts), shard_count)
                all_classes = [cls for p in parts for cls in p["classes"]]
                self.assertEqual(sorted(all_classes), expected_classes)
                self.assertEqual(sum(p["expected_test_count"] for p in parts), 275)
                counts = [p["expected_test_count"] for p in parts]
                self.assertLessEqual(max(counts) - min(counts), 2)

        plan_path = self.root / "plan.json"
        plan_args = argparse.Namespace(
            manifest=shards.SUITES.DEFAULT_MANIFEST,
            event_name="workflow_dispatch",
            event_action="",
            added_label="",
            pr_labels_json="[]",
            input_shard_count="3",
            input_sharding_mode="class_partition",
            plan_out=plan_path,
            github_output=self.root / "gh_output.txt",
        )
        code, _, _ = self._run(shards.command_plan, plan_args)
        self.assertEqual(code, 0)
        cls_code, cls_out, _ = self._run(
            shards.command_shard_classes,
            argparse.Namespace(plan=plan_path, shard_index=1),
        )
        self.assertEqual(cls_code, 0)
        self.assertTrue(len(cls_out.strip().split(",")) >= 1)

    def test_inspect_shard_accepts_fresh_valid_subset_and_rejects_empty_or_unsharded(self):
        results_dir = self.root / "managedDevice"
        xml_path = results_dir / shards.EXPECTED_XML_RELPATH
        xml_path.parent.mkdir(parents=True)
        started = self.root / "started"
        finished = self.root / "finished"
        started.write_text("100", encoding="utf-8")
        finished.write_text("420", encoding="utf-8")
        meta_out = self.root / "shard-metadata.json"

        subset = self.expected_275[:138]
        ET.ElementTree(build_xml(subset)).write(xml_path, encoding="utf-8", xml_declaration=True)
        os.utime(xml_path, (150, 150))

        args = argparse.Namespace(
            manifest=shards.SUITES.DEFAULT_MANIFEST,
            shard_index=0,
            shard_count=2,
            sharding_mode="runner_args",
            started_at=started,
            finished_at=finished,
            job_started_at=None,
            gmd_outcome="success",
            results_dir=results_dir,
            metadata_out=meta_out,
        )
        code, stdout, _ = self._run(shards.command_inspect_shard, args)
        meta = json.loads(meta_out.read_text(encoding="utf-8"))
        self.assertEqual(code, 0)
        self.assertIn("GMD_SHARD_INSPECT_SUBSET_PASS", stdout)
        self.assertEqual(meta["shard_integrity_status"], "valid_subset")
        self.assertFalse(meta["union_verified"])
        self.assertEqual(meta["gmd_duration_seconds"], 320)

        # 0-test shard must fail as harness failure
        ET.ElementTree(build_xml([])).write(xml_path, encoding="utf-8", xml_declaration=True)
        os.utime(xml_path, (150, 150))
        code, _, stderr = self._run(shards.command_inspect_shard, args)
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_SHARD_EMPTY", stderr)

        # Full 275 tests on shard_count=2 must fail as unsharded
        ET.ElementTree(build_xml(self.expected_275)).write(xml_path, encoding="utf-8", xml_declaration=True)
        os.utime(xml_path, (150, 150))
        code, _, stderr = self._run(shards.command_inspect_shard, args)
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_SHARD_NOT_SPLIT", stderr)

        # Stale XML must fail
        ET.ElementTree(build_xml(subset)).write(xml_path, encoding="utf-8", xml_declaration=True)
        os.utime(xml_path, (99, 99))
        code, _, stderr = self._run(shards.command_inspect_shard, args)
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_FRESH_XML_REQUIRED", stderr)

        # Quarantined identity in non-quarantined shard must fail
        quarantined_one = shards.SUITES.receipt_payload(self.manifest, "quarantine")["expected"][0]
        ET.ElementTree(build_xml(subset[:10] + [quarantined_one])).write(xml_path, encoding="utf-8", xml_declaration=True)
        os.utime(xml_path, (150, 150))
        code, _, stderr = self._run(shards.command_inspect_shard, args)
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_UNEXPECTED_IDENTITY", stderr)

        # Test failure marks valid_subset_red and exits 1
        ET.ElementTree(build_xml(subset, failures=1)).write(xml_path, encoding="utf-8", xml_declaration=True)
        os.utime(xml_path, (150, 150))
        code, _, stderr = self._run(shards.command_inspect_shard, args)
        meta = json.loads(meta_out.read_text(encoding="utf-8"))
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_TEST_FAILURE", stderr)
        self.assertEqual(meta["shard_integrity_status"], "valid_subset_red")

    def test_verify_union_passes_exact_275_for_2_3_4_shards(self):
        for shard_count in (2, 3, 4):
            with self.subTest(shard_count=shard_count):
                artifacts = self.root / f"artifacts-{shard_count}"
                for idx in range(shard_count):
                    chunk = self.expected_275[idx::shard_count]
                    self._write_shard_artifact(artifacts, idx, shard_count, chunk)
                out_json = self.root / f"union-{shard_count}.json"
                out_md = self.root / f"union-{shard_count}.md"
                args = argparse.Namespace(
                    manifest=shards.SUITES.DEFAULT_MANIFEST,
                    shard_count=shard_count,
                    sharding_mode="runner_args",
                    artifacts_dir=artifacts,
                    expected_sha="abc123",
                    expected_run_id="999",
                    expected_run_attempt="1",
                    shard_job_result="success",
                    verification_out=out_json,
                    summary_out=out_md,
                )
                code, stdout, _ = self._run(shards.command_verify_union, args)
                report = json.loads(out_json.read_text(encoding="utf-8"))
                self.assertEqual(code, 0)
                self.assertIn("ANDROID_TEST_SUITE_SHARD_UNION_PASS", stdout)
                self.assertEqual(report["sample_status"], "valid")
                self.assertTrue(report["exact_union_match"])
                self.assertEqual(report["total_tests"], 275)
                self.assertTrue(out_md.is_file())

    def test_verify_union_rejects_partial_missing_identity(self):
        artifacts = self.root / "artifacts-missing"
        # Drop 1 identity from shard 1 (partial match must never pass)
        self._write_shard_artifact(artifacts, 0, 2, self.expected_275[0::2])
        self._write_shard_artifact(artifacts, 1, 2, self.expected_275[1::2][:-1])
        out_json = self.root / "union-missing.json"
        args = argparse.Namespace(
            manifest=shards.SUITES.DEFAULT_MANIFEST,
            shard_count=2,
            sharding_mode="runner_args",
            artifacts_dir=artifacts,
            expected_sha="abc123",
            expected_run_id="999",
            expected_run_attempt="1",
            shard_job_result="success",
            verification_out=out_json,
            summary_out=None,
        )
        code, _, stderr = self._run(shards.command_verify_union, args)
        report = json.loads(out_json.read_text(encoding="utf-8"))
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_INVENTORY_MISMATCH", stderr)
        self.assertEqual(report["sample_status"], "infra-invalid")
        self.assertEqual(len(report["missing_identities"]), 1)

    def test_verify_union_rejects_cross_shard_duplicate(self):
        artifacts = self.root / "artifacts-dup"
        self._write_shard_artifact(artifacts, 0, 2, self.expected_275[0::2])
        # Include one identity from shard 0 inside shard 1
        self._write_shard_artifact(artifacts, 1, 2, self.expected_275[1::2] + [self.expected_275[0]])
        out_json = self.root / "union-dup.json"
        args = argparse.Namespace(
            manifest=shards.SUITES.DEFAULT_MANIFEST,
            shard_count=2,
            sharding_mode="runner_args",
            artifacts_dir=artifacts,
            expected_sha="abc123",
            expected_run_id="999",
            expected_run_attempt="1",
            shard_job_result="success",
            verification_out=out_json,
            summary_out=None,
        )
        code, _, stderr = self._run(shards.command_verify_union, args)
        report = json.loads(out_json.read_text(encoding="utf-8"))
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_SHARD_DUPLICATE", stderr)
        self.assertEqual(report["sample_status"], "infra-invalid")
        self.assertEqual(report["duplicate_identities"], [self.expected_275[0]])

    def test_verify_union_marks_valid_red_on_test_failure(self):
        artifacts = self.root / "artifacts-red"
        self._write_shard_artifact(artifacts, 0, 2, self.expected_275[0::2], failures=1)
        self._write_shard_artifact(artifacts, 1, 2, self.expected_275[1::2])
        out_json = self.root / "union-red.json"
        args = argparse.Namespace(
            manifest=shards.SUITES.DEFAULT_MANIFEST,
            shard_count=2,
            sharding_mode="runner_args",
            artifacts_dir=artifacts,
            expected_sha="abc123",
            expected_run_id="999",
            expected_run_attempt="1",
            shard_job_result="failure",
            verification_out=out_json,
            summary_out=None,
        )
        code, _, stderr = self._run(shards.command_verify_union, args)
        report = json.loads(out_json.read_text(encoding="utf-8"))
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_TEST_FAILURE", stderr)
        self.assertEqual(report["sample_status"], "valid")
        self.assertTrue(report["exact_union_match"])
        self.assertEqual(report["total_failures"], 1)

    def test_verify_union_rejects_missing_shard_artifact(self):
        artifacts = self.root / "artifacts-missing-dir"
        self._write_shard_artifact(artifacts, 0, 2, self.expected_275[0::2])
        out_json = self.root / "union-missing-dir.json"
        args = argparse.Namespace(
            manifest=shards.SUITES.DEFAULT_MANIFEST,
            shard_count=2,
            sharding_mode="runner_args",
            artifacts_dir=artifacts,
            expected_sha="abc123",
            expected_run_id="999",
            expected_run_attempt="1",
            shard_job_result="failure",
            verification_out=out_json,
            summary_out=None,
        )
        code, _, stderr = self._run(shards.command_verify_union, args)
        report = json.loads(out_json.read_text(encoding="utf-8"))
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_SHARD_INFRA_INVALID", stderr)
        self.assertEqual(report["sample_status"], "infra-invalid")

    def test_verify_union_rejects_sha_mismatch_and_observed_drift(self):
        artifacts = self.root / "artifacts-drift"
        self._write_shard_artifact(artifacts, 0, 2, self.expected_275[0::2], sha="wrong-sha")
        self._write_shard_artifact(artifacts, 1, 2, self.expected_275[1::2])
        out_json = self.root / "union-sha.json"
        args = argparse.Namespace(
            manifest=shards.SUITES.DEFAULT_MANIFEST,
            shard_count=2,
            sharding_mode="runner_args",
            artifacts_dir=artifacts,
            expected_sha="abc123",
            expected_run_id="999",
            expected_run_attempt="1",
            shard_job_result="success",
            verification_out=out_json,
            summary_out=None,
        )
        code, _, stderr = self._run(shards.command_verify_union, args)
        report = json.loads(out_json.read_text(encoding="utf-8"))
        self.assertEqual(code, 1)
        self.assertIn("ANDROID_TEST_SUITE_SHARD_INFRA_INVALID", stderr)
        self.assertEqual(report["shards"][0]["reason"], "ANDROID_TEST_SUITE_SHARD_SHA_MISMATCH")

        artifacts2 = self.root / "artifacts-observed-drift"
        self._write_shard_artifact(
            artifacts2, 0, 2, self.expected_275[0::2], tamper_metadata_observed=self.expected_275[0::2][:-1]
        )
        self._write_shard_artifact(artifacts2, 1, 2, self.expected_275[1::2])
        args.artifacts_dir = artifacts2
        args.verification_out = self.root / "union-drift.json"
        code, _, _ = self._run(shards.command_verify_union, args)
        report2 = json.loads(args.verification_out.read_text(encoding="utf-8"))
        self.assertEqual(code, 1)
        self.assertEqual(report2["shards"][0]["reason"], "ANDROID_TEST_SUITE_SHARD_OBSERVED_DRIFT")

    def test_summarize_jobs(self):
        jobs_file = self.root / "jobs.json"
        jobs_file.write_text(
            json.dumps(
                {
                    "jobs": [
                        {
                            "name": "GMD sharding 計画と receipt 確認",
                            "created_at": "2026-12-21T10:00:00Z",
                            "started_at": "2026-12-21T10:00:05Z",
                            "completed_at": "2026-12-21T10:00:20Z",
                            "conclusion": "success",
                        },
                        {
                            "name": "Android 17 GMD sharding (runner_args) shard 0/2",
                            "created_at": "2026-12-21T10:00:21Z",
                            "started_at": "2026-12-21T10:00:31Z",
                            "completed_at": "2026-12-21T10:15:31Z",
                            "conclusion": "success",
                        },
                        {
                            "name": "Android 17 GMD sharding (runner_args) shard 1/2",
                            "created_at": "2026-12-21T10:00:21Z",
                            "started_at": "2026-12-21T10:00:41Z",
                            "completed_at": "2026-12-21T10:16:41Z",
                            "conclusion": "success",
                        },
                        {
                            "name": "Android 17 GMD sharding union 検証 (2 shards, runner_args)",
                            "created_at": "2026-12-21T10:16:42Z",
                            "started_at": "2026-12-21T10:16:47Z",
                            "completed_at": "2026-12-21T10:17:05Z",
                            "conclusion": "success",
                        },
                    ]
                }
            ),
            encoding="utf-8",
        )
        args = argparse.Namespace(jobs_json=jobs_file, out=None)
        code, stdout, _ = self._run(shards.command_summarize_jobs, args)
        self.assertEqual(code, 0)
        summary = json.loads(stdout)
        self.assertEqual(summary["shard_count"], 2)
        self.assertEqual(summary["wall_from_started_minutes"], 17.0)
        self.assertEqual(summary["sum_shard_job_minutes"], 31.0)
        self.assertEqual(summary["max_queue_wait_seconds"], 20.0)
        self.assertEqual(summary["delta_vs_smoke_baseline_minutes"], 4.8)
        self.assertEqual(summary["delta_vs_non_quarantined_baseline_minutes"], -10.82)


if __name__ == "__main__":
    unittest.main()
