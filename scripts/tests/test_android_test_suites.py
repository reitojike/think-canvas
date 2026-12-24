"""Runner XML の inventory / freshness / failure semantics を検証する。"""
import argparse
from contextlib import redirect_stderr, redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

SCRIPT = Path(__file__).resolve().parents[1] / "check-android-test-suites.py"
spec = importlib.util.spec_from_file_location("suites", SCRIPT)
suites = importlib.util.module_from_spec(spec)
spec.loader.exec_module(suites)


class RunnerXmlContractTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.xml = self.root / "app/build/outputs/androidTest-results/managedDevice/debug/pixel9Api37/TEST-pixel9Api37.xml"
        self.xml.parent.mkdir(parents=True)
        self.started = self.root / "started"
        self.started.write_text("100", encoding="utf-8")
        self.result = self.root / "verification.json"
        self.manifest = suites.validate_manifest(suites.DEFAULT_MANIFEST)
        self.patch = patch.object(suites, "ROOT", self.root)
        self.patch.start()
        self.addCleanup(self.patch.stop)

    def document(self, lane="quarantine"):
        identities = suites.receipt_payload(self.manifest, lane)["expected"]
        root = ET.Element("testsuites", tests=str(len(identities)), failures="0", errors="0", skipped="0")
        child = ET.SubElement(root, "testsuite", tests=str(len(identities)), failures="0", errors="0", skipped="0")
        properties = ET.SubElement(child, "properties")
        ET.SubElement(properties, "property", name="device", value="_app_pixel9Api37DebugAndroidTest")
        for identity in identities:
            cls, method = identity.split("#")
            ET.SubElement(child, "testcase", classname=cls, name=method)
        return root

    def verify(self, root=None, lane="quarantine", stale=False):
        if root is not None:
            ET.ElementTree(root).write(self.xml, encoding="utf-8", xml_declaration=True)
            os.utime(self.xml, (99 if stale else 101, 99 if stale else 101))
        args = argparse.Namespace(manifest=suites.DEFAULT_MANIFEST, suite=lane,
                                  started_at=self.started, verification_out=self.result)
        code = 0
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            try:
                suites.command_verify_suite(args)
            except SystemExit as exc:
                code = exc.code
        return code, json.loads(self.result.read_text(encoding="utf-8"))

    def test_all_four_exact_lanes(self):
        for lane, count in derived_lane_counts(self.manifest).items():
            with self.subTest(lane=lane):
                self.assertGreater(count, 0)
                code, receipt = self.verify(self.document(lane), lane)
                self.assertEqual((code, receipt["sample_status"], receipt["tests"]), (0, "valid", count))
                self.assertEqual(receipt["expected_count"], count)

    def test_inventory_drift_without_count_constants_is_caught_by_exact_xml(self):
        # manifest に1件足すと件数は自動で追従するが、その identity を含まない fresh XML は通らない。
        drifted = json.loads(suites.DEFAULT_MANIFEST.read_text(encoding="utf-8"))
        drifted["suites"]["full_only"] = sorted(
            drifted["suites"]["full_only"] + ["com.thinkcanvas.canvas.AddedTest#addedButNotRun"])
        path = self.root / "drifted.json"
        path.write_text(json.dumps(drifted), encoding="utf-8")
        ET.ElementTree(self.document("full")).write(self.xml, encoding="utf-8", xml_declaration=True)
        os.utime(self.xml, (101, 101))
        args = argparse.Namespace(manifest=path, suite="full", started_at=self.started,
                                  verification_out=self.result)
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()) as stderr:
            with self.assertRaises(SystemExit):
                suites.command_verify_suite(args)
        receipt = json.loads(self.result.read_text(encoding="utf-8"))
        self.assertEqual(receipt["expected_count"], derived_lane_counts(self.manifest)["full"] + 1)
        self.assertEqual((receipt["sample_status"], receipt["reason"]),
                         ("infra-invalid", "ANDROID_TEST_SUITE_INVENTORY_MISMATCH"))
        self.assertIn("ANDROID_TEST_SUITE_INVENTORY_MISMATCH", stderr.getvalue())

    def test_test_failure_is_valid_red(self):
        root = self.document()
        for element in (root, root.find("testsuite")):
            element.set("failures", "1")
        ET.SubElement(root.find(".//testcase"), "failure", message="IME visibility timeout")
        code, receipt = self.verify(root)
        self.assertEqual((code, receipt["sample_status"], receipt["failures"]), (1, "valid", 1))

    def test_test_error_is_valid_red(self):
        root = self.document()
        for element in (root, root.find("testsuite")):
            element.set("errors", "1")
        ET.SubElement(root.find(".//testcase"), "error")
        code, receipt = self.verify(root)
        self.assertEqual((code, receipt["sample_status"], receipt["errors"]), (1, "valid", 1))

    def test_same_count_wrong_identity_is_invalid(self):
        root = self.document()
        root.find(".//testcase").set("name", "wrongIdentity")
        self.assert_invalid(self.verify(root))

    def test_duplicate_identity_is_invalid(self):
        root = self.document()
        first, second = root.findall(".//testcase")[:2]
        second.attrib.update(first.attrib)
        self.assert_invalid(self.verify(root))

    def test_full_in_smoke_is_invalid(self):
        self.assert_invalid(self.verify(self.document("full"), "smoke"))

    def test_missing_xml_is_invalid(self):
        code, receipt = self.verify()
        self.assertEqual((code, receipt["sample_status"], receipt["tests"]), (1, "infra-invalid", None))

    def test_stale_xml_is_invalid(self):
        self.assert_invalid(self.verify(self.document(), stale=True))

    def test_partial_xml_is_invalid(self):
        self.xml.write_text("<testsuites>", encoding="utf-8")
        self.assert_invalid(self.verify())

    def test_root_counter_mismatch_is_invalid(self):
        root = self.document()
        root.set("tests", "39")
        self.assert_invalid(self.verify(root))

    def test_child_counter_mismatch_is_invalid(self):
        root = self.document()
        root.find("testsuite").set("tests", "39")
        self.assert_invalid(self.verify(root))

    def test_wrong_device_is_invalid(self):
        root = self.document()
        root.find(".//property").set("value", "another-device")
        self.assert_invalid(self.verify(root))

    def test_skipped_is_incomplete(self):
        root = self.document()
        for element in (root, root.find("testsuite")):
            element.set("skipped", "1")
        ET.SubElement(root.find(".//testcase"), "skipped")
        self.assert_invalid(self.verify(root))

    def assert_invalid(self, result):
        code, receipt = result
        self.assertEqual((code, receipt["sample_status"]), (1, "infra-invalid"))


def derived_lane_counts(manifest):
    """script とは別に、manifest のリストから lane ごとの件数を求める。"""
    full = {identity for values in manifest["suites"].values() for identity in values}
    quarantine = set(manifest["quarantine"]["expected"])
    return {
        "smoke": len(set(manifest["suites"]["smoke"]) - quarantine),
        "non-quarantined": len(full - quarantine),
        "quarantine": len(quarantine),
        "full": len(full),
    }


class ManifestDerivationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.base = json.loads(suites.DEFAULT_MANIFEST.read_text(encoding="utf-8"))

    def validate(self, manifest):
        path = Path(self.temporary.name) / "manifest.json"
        path.write_text(json.dumps(manifest), encoding="utf-8")
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()) as stderr:
            try:
                return 0, suites.validate_manifest(path), ""
            except SystemExit as exc:
                return exc.code, None, stderr.getvalue()

    def mutated(self, change):
        manifest = json.loads(json.dumps(self.base))
        change(manifest)
        return manifest

    def test_script_has_no_fixed_count_constants(self):
        self.assertFalse(hasattr(suites, "LANE_COUNTS"))
        self.assertFalse(hasattr(suites, "MIGRATION_COUNTS"))
        self.assertEqual(suites.LANES, ("smoke", "non-quarantined", "quarantine", "full"))

    def test_planning_and_expected_counts_are_list_lengths(self):
        manifest = suites.validate_manifest(suites.DEFAULT_MANIFEST)
        for lane, count in derived_lane_counts(manifest).items():
            with self.subTest(lane=lane):
                payload = suites.receipt_payload(manifest, lane)
                self.assertEqual(payload["expected_count"], count)
                self.assertEqual(len(payload["expected"]), count)
                self.assertEqual(payload["planning_counts"],
                                 {c: len(manifest["suites"][c]) for c in suites.CATEGORIES})
                self.assertEqual(payload["planning_count"], sum(payload["planning_counts"].values()))

    def test_adding_or_moving_an_identity_updates_counts_without_script_changes(self):
        added = "com.thinkcanvas.canvas.AddedTest#newlyAdded"
        def add(manifest):
            manifest["suites"]["full_only"] = sorted(manifest["suites"]["full_only"] + [added])
        code, manifest, _ = self.validate(self.mutated(add))
        self.assertEqual(code, 0)
        before = derived_lane_counts(self.base)
        self.assertEqual(suites.receipt_payload(manifest, "full")["expected_count"], before["full"] + 1)
        self.assertEqual(suites.receipt_payload(manifest, "smoke")["expected_count"], before["smoke"])

        moved = next(i for i in self.base["suites"]["full_only"] if i not in self.base["quarantine"]["expected"])
        def promote(manifest):
            manifest["suites"]["full_only"].remove(moved)
            manifest["suites"]["smoke"] = sorted(manifest["suites"]["smoke"] + [moved])
        code, manifest, _ = self.validate(self.mutated(promote))
        self.assertEqual(code, 0)
        self.assertEqual(suites.receipt_payload(manifest, "smoke")["expected_count"], before["smoke"] + 1)
        self.assertEqual(suites.receipt_payload(manifest, "full")["expected_count"], before["full"])

    def test_structural_checks_remain_strict(self):
        first = self.base["suites"]["smoke"][0]
        cases = {
            "ANDROID_TEST_SUITE_MANIFEST_DUPLICATE":
                lambda m: m["suites"].__setitem__("full_only", sorted(m["suites"]["full_only"] + [first])),
            "ANDROID_TEST_SUITE_MANIFEST_SORT_ORDER":
                lambda m: m["suites"]["full_only"].reverse(),
            "ANDROID_TEST_SUITE_MANIFEST_IDENTITY":
                lambda m: m["suites"].__setitem__("review_required", ["not-an-identity"]),
            "ANDROID_TEST_SUITE_MANIFEST_CATEGORIES":
                lambda m: m["suites"].pop("jvm_candidate"),
        }
        for code_name, change in cases.items():
            with self.subTest(code_name):
                code, _, stderr = self.validate(self.mutated(change))
                self.assertEqual(code, 1)
                self.assertIn(code_name, stderr)

    def test_quarantine_is_checked_against_manifest_values(self):
        unknown = "com.thinkcanvas.canvas.UnknownTest#notInManifest"
        cases = {
            "ANDROID_TEST_SUITE_QUARANTINE_MISMATCH": [
                lambda m: m["quarantine"].__setitem__("expected", sorted(m["quarantine"]["expected"] + [unknown])),
                lambda m: m["quarantine"]["expected"].reverse(),
                lambda m: m["quarantine"]["expected"].append(m["quarantine"]["expected"][-1]),
            ],
            "ANDROID_TEST_SUITE_QUARANTINE_INVALID": [
                lambda m: m["quarantine"].__setitem__("issue", "106"),
                lambda m: m["quarantine"].__setitem__("issue", 0),
                lambda m: m["quarantine"].__setitem__("issue", True),
                lambda m: m["quarantine"].__setitem__("review_date", "2026-13-01"),
                lambda m: m["quarantine"].__setitem__("review_date", "20261030"),
                lambda m: m["quarantine"].__setitem__("expected", "not-a-list"),
                lambda m: m.pop("quarantine"),
            ],
        }
        for code_name, changes in cases.items():
            for index, change in enumerate(changes):
                with self.subTest(code_name, index=index):
                    code, _, stderr = self.validate(self.mutated(change))
                    self.assertEqual(code, 1)
                    self.assertIn(code_name, stderr)

    def test_quarantine_values_come_from_the_manifest(self):
        def change(manifest):
            manifest["quarantine"].update(issue=999, review_date="2027-01-15")
            manifest["quarantine"]["expected"] = manifest["quarantine"]["expected"][:2]
        code, manifest, _ = self.validate(self.mutated(change))
        self.assertEqual(code, 0)
        payload = suites.receipt_payload(manifest, "quarantine")
        self.assertEqual(payload["expected"], self.base["quarantine"]["expected"][:2])
        self.assertEqual(payload["expected_count"], 2)


if __name__ == "__main__":
    unittest.main()
