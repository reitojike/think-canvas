#!/usr/bin/env python3
"""GMD シャーディング実験レーン用の計画・shard 検査・union 照合・集計スクリプト。

静的 suite manifest と既存 check-android-test-suites.py の契約をそのまま参照し、
各 shard の XML 整合性検査と shard 横断の exact 275 identity union 照合を行う。
per-shard の部分一致では合格にしない。
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from datetime import datetime
import importlib.util
import json
import os
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
CHECK_SUITES_SCRIPT = ROOT / "scripts/check-android-test-suites.py"
TARGET_LANE = "non-quarantined"
ALLOWED_SHARD_COUNTS = (2, 3, 4)
ALLOWED_MODES = ("runner_args", "class_partition")
EXPECTED_DEVICE = "_app_pixel9Api37DebugAndroidTest"
EXPECTED_XML_RELPATH = Path("debug/pixel9Api37/TEST-pixel9Api37.xml")
LABEL_RE = re.compile(r"^gmd-shards:([234])(?:-(class))?$")
BASELINE_SMOKE_MIN = 12.20
BASELINE_NON_QUARANTINED_MIN = 27.82


def _load_suites_module():
    spec = importlib.util.spec_from_file_location("check_android_test_suites", CHECK_SUITES_SCRIPT)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Could not load {CHECK_SUITES_SCRIPT}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


SUITES = _load_suites_module()


def fail(code: str, detail: str | None = None) -> None:
    print(f"{code}: {detail}" if detail else code, file=sys.stderr)
    raise SystemExit(1)


def parse_label(label: str) -> tuple[int, str]:
    match = LABEL_RE.fullmatch(label.strip())
    if not match:
        fail("GMD_SHARD_INVALID_LABEL", label)
    shard_count = int(match.group(1))
    mode = "class_partition" if match.group(2) == "class" else "runner_args"
    return shard_count, mode


def resolve_plan_config(
    event_name: str,
    event_action: str,
    added_label: str,
    pr_labels: list[str],
    input_shard_count: str,
    input_sharding_mode: str,
) -> tuple[int, str]:
    if event_name == "workflow_dispatch":
        raw_count = input_shard_count.strip() or "2"
        raw_mode = input_sharding_mode.strip() or "runner_args"
        if not raw_count.isdigit() or int(raw_count) not in ALLOWED_SHARD_COUNTS:
            fail("GMD_SHARD_INVALID_COUNT", raw_count)
        if raw_mode not in ALLOWED_MODES:
            fail("GMD_SHARD_INVALID_MODE", raw_mode)
        return int(raw_count), raw_mode

    if event_name == "pull_request":
        if event_action == "labeled":
            return parse_label(added_label)
        matching = [lbl for lbl in pr_labels if lbl.startswith("gmd-shards:")]
        if not matching:
            return 2, "runner_args"
        if len(matching) > 1:
            fail("GMD_SHARD_AMBIGUOUS_LABELS", ", ".join(sorted(matching)))
        return parse_label(matching[0])

    fail("GMD_SHARD_UNSUPPORTED_EVENT", event_name)


def build_class_partitions(expected_identities: list[str], shard_count: int) -> list[dict]:
    """non-quarantined の class をテスト件数降順で決定論的に greedy 分割する（代替方式用）。"""
    by_class: dict[str, list[str]] = defaultdict(list)
    for identity in expected_identities:
        cls, _ = identity.split("#", 1)
        by_class[cls].append(identity)

    ranked_classes = sorted(by_class.items(), key=lambda item: (-len(item[1]), item[0]))
    bins: list[dict] = [
        {"shard_index": idx, "classes": [], "expected_test_count": 0}
        for idx in range(shard_count)
    ]
    for cls, methods in ranked_classes:
        target = min(bins, key=lambda b: (b["expected_test_count"], b["shard_index"]))
        target["classes"].append(cls)
        target["expected_test_count"] += len(methods)

    for entry in bins:
        entry["classes"].sort()
        if not entry["classes"] or entry["expected_test_count"] <= 0:
            fail("GMD_SHARD_EMPTY_PARTITION", f"shard {entry['shard_index']}")

    return bins


def parse_and_validate_xml(xml_path: Path) -> dict:
    """単一 XML の構文・counter・device・skipped・identity を検証して返す。"""
    try:
        raw = xml_path.read_text(encoding="utf-8-sig")
    except (OSError, UnicodeError):
        return {"ok": False, "error": "ANDROID_TEST_SUITE_INVALID_XML"}
    if "<!DOCTYPE" in raw.upper() or "<!ENTITY" in raw.upper():
        return {"ok": False, "error": "ANDROID_TEST_SUITE_INVALID_XML"}
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        return {"ok": False, "error": "ANDROID_TEST_SUITE_INVALID_XML"}

    cases = root.findall(".//testcase")
    actual = [f'{case.get("classname")}#{case.get("name")}' for case in cases]
    tests = len(cases)
    failures = sum(len(case.findall("failure")) for case in cases)
    errors = sum(len(case.findall("error")) for case in cases)
    skipped = sum(len(case.findall("skipped")) for case in cases)

    if root.tag != "testsuites" or any(
        not re.fullmatch(r"[0-9]+", root.get(key, "")) or int(root.get(key)) != val
        for key, val in {
            "tests": tests,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
        }.items()
    ):
        return {
            "ok": False,
            "error": "ANDROID_TEST_SUITE_COUNTER_MISMATCH",
            "tests": tests,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "observed": sorted(actual),
        }

    suites_el = root.findall("testsuite")
    if not suites_el or any(
        not re.fullmatch(r"[0-9]+", suite.get(key, "")) or int(suite.get(key)) != val
        for suite in suites_el
        for key, val in {
            "tests": len(suite.findall("testcase")),
            "failures": sum(len(c.findall("failure")) for c in suite.findall("testcase")),
            "errors": sum(len(c.findall("error")) for c in suite.findall("testcase")),
            "skipped": sum(len(c.findall("skipped")) for c in suite.findall("testcase")),
        }.items()
    ):
        return {
            "ok": False,
            "error": "ANDROID_TEST_SUITE_INCOMPLETE_COUNTERS",
            "tests": tests,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "observed": sorted(actual),
        }

    devices = root.findall('.//property[@name="device"]')
    if not devices or any(device.get("value") != EXPECTED_DEVICE for device in devices):
        return {
            "ok": False,
            "error": "ANDROID_TEST_SUITE_DEVICE_MISMATCH",
            "tests": tests,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "observed": sorted(actual),
        }

    if skipped > 0:
        return {
            "ok": False,
            "error": "ANDROID_TEST_SUITE_SKIPPED",
            "tests": tests,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "observed": sorted(actual),
        }

    if tests == 0:
        return {
            "ok": False,
            "error": "ANDROID_TEST_SUITE_SHARD_EMPTY",
            "tests": 0,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "observed": [],
        }

    if len(actual) != len(set(actual)):
        duplicates = sorted(identity for identity, count in Counter(actual).items() if count > 1)
        return {
            "ok": False,
            "error": "ANDROID_TEST_SUITE_SHARD_DUPLICATE",
            "tests": tests,
            "failures": failures,
            "errors": errors,
            "skipped": skipped,
            "observed": sorted(actual),
            "duplicates": duplicates,
        }

    xml_time_seconds: float | None = 0.0
    for suite in suites_el:
        raw_time = suite.get("time")
        if raw_time is None:
            xml_time_seconds = None
            break
        try:
            xml_time_seconds += float(raw_time)
        except ValueError:
            xml_time_seconds = None
            break
    if xml_time_seconds is not None:
        xml_time_seconds = round(xml_time_seconds, 3)

    return {
        "ok": True,
        "tests": tests,
        "failures": failures,
        "errors": errors,
        "skipped": skipped,
        "xml_time_seconds": xml_time_seconds,
        "observed": sorted(actual),
    }


def _read_epoch(path: Path | None) -> int | None:
    if path is None or not path.is_file():
        return None
    try:
        value = int(path.read_text(encoding="utf-8").strip())
    except (OSError, ValueError):
        return None
    return value if value > 0 else None


def command_plan(args: argparse.Namespace) -> None:
    manifest = SUITES.validate_manifest(args.manifest)
    receipt = SUITES.receipt_payload(manifest, TARGET_LANE)
    pr_labels = json.loads(args.pr_labels_json) if args.pr_labels_json else []
    if not isinstance(pr_labels, list) or not all(isinstance(v, str) for v in pr_labels):
        fail("GMD_SHARD_INVALID_PR_LABELS")

    shard_count, sharding_mode = resolve_plan_config(
        event_name=args.event_name,
        event_action=args.event_action or "",
        added_label=args.added_label or "",
        pr_labels=pr_labels,
        input_shard_count=args.input_shard_count or "",
        input_sharding_mode=args.input_sharding_mode or "",
    )
    matrix = {
        "include": [
            {"shard_index": idx, "shard_number": idx + 1}
            for idx in range(shard_count)
        ]
    }
    class_partitions = build_class_partitions(receipt["expected"], shard_count)
    plan = {
        "schema_version": 1,
        "lane": TARGET_LANE,
        "expected_count": receipt["expected_count"],
        "shard_count": shard_count,
        "sharding_mode": sharding_mode,
        "matrix": matrix,
        "class_partitions": class_partitions,
        "sha": os.environ.get("GITHUB_SHA"),
        "run_id": os.environ.get("GITHUB_RUN_ID"),
        "run_attempt": os.environ.get("GITHUB_RUN_ATTEMPT"),
        "event": args.event_name,
    }
    if args.plan_out:
        args.plan_out.parent.mkdir(parents=True, exist_ok=True)
        args.plan_out.write_text(json.dumps(plan, indent=2) + "\n", encoding="utf-8")
    if args.github_output:
        args.github_output.parent.mkdir(parents=True, exist_ok=True)
        with args.github_output.open("a", encoding="utf-8") as fh:
            fh.write(f"shard_count={shard_count}\n")
            fh.write(f"sharding_mode={sharding_mode}\n")
            fh.write(f"matrix_json={json.dumps(matrix, separators=(',', ':'))}\n")
    print(json.dumps(plan, indent=2))


def command_inspect_shard(args: argparse.Namespace) -> None:
    if args.shard_count not in ALLOWED_SHARD_COUNTS:
        fail("GMD_SHARD_INVALID_COUNT", str(args.shard_count))
    if not (0 <= args.shard_index < args.shard_count):
        fail("GMD_SHARD_INVALID_INDEX", f"{args.shard_index}/{args.shard_count}")
    if args.sharding_mode not in ALLOWED_MODES:
        fail("GMD_SHARD_INVALID_MODE", args.sharding_mode)

    manifest = SUITES.validate_manifest(args.manifest)
    receipt = SUITES.receipt_payload(manifest, TARGET_LANE)
    expected_set = set(receipt["expected"])

    started = _read_epoch(args.started_at)
    finished = _read_epoch(args.finished_at)
    job_started = _read_epoch(args.job_started_at)

    metadata: dict = {
        "schema_version": 1,
        "lane": TARGET_LANE,
        "shard_index": args.shard_index,
        "shard_count": args.shard_count,
        "sharding_mode": args.sharding_mode,
        "gmd_outcome": args.gmd_outcome,
        "started_at": started,
        "finished_at": finished,
        "gmd_duration_seconds": (
            max(0, finished - started) if started is not None and finished is not None else None
        ),
        "job_started_at": job_started,
        "job_elapsed_seconds": (
            max(0, finished - job_started)
            if job_started is not None and finished is not None
            else None
        ),
        "sha": os.environ.get("GITHUB_SHA"),
        "run_id": os.environ.get("GITHUB_RUN_ID"),
        "run_attempt": os.environ.get("GITHUB_RUN_ATTEMPT"),
        "union_verified": False,
        "note": "per-shard integrity check only; exact 275 union is verified by verify-union",
        "shard_integrity_status": "infra-invalid",
        "reason": "XML missing/incomplete",
        "tests": None,
        "failures": None,
        "errors": None,
        "skipped": None,
        "xml_time_seconds": None,
        "observed": [],
    }

    def save() -> None:
        args.metadata_out.parent.mkdir(parents=True, exist_ok=True)
        args.metadata_out.write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")

    def reject(code: str) -> None:
        metadata["reason"] = code
        save()
        fail(code)

    save()
    if started is None:
        reject("ANDROID_TEST_SUITE_STARTED_AT_INVALID")

    result_dir = args.results_dir
    expected_file = result_dir / EXPECTED_XML_RELPATH
    files = sorted(result_dir.rglob("TEST-*.xml")) if result_dir.exists() else []
    if files != [expected_file] or not expected_file.is_file() or expected_file.stat().st_mtime < started:
        reject("ANDROID_TEST_SUITE_FRESH_XML_REQUIRED")

    parsed = parse_and_validate_xml(expected_file)
    for key in ("tests", "failures", "errors", "skipped", "xml_time_seconds", "observed"):
        if key in parsed:
            metadata[key] = parsed[key]

    if not parsed["ok"]:
        reject(parsed["error"])

    unexpected = sorted(set(parsed["observed"]) - expected_set)
    if unexpected:
        metadata["unexpected_identities"] = unexpected
        reject("ANDROID_TEST_SUITE_UNEXPECTED_IDENTITY")

    if args.shard_count > 1 and parsed["tests"] == len(expected_set):
        reject("ANDROID_TEST_SUITE_SHARD_NOT_SPLIT")

    if parsed["failures"] or parsed["errors"]:
        metadata.update(
            shard_integrity_status="valid_subset_red",
            reason="fresh shard XML valid subset with test failure/error",
        )
        save()
        fail("ANDROID_TEST_SUITE_TEST_FAILURE")

    metadata.update(
        shard_integrity_status="valid_subset",
        reason="fresh shard XML valid subset (awaiting cross-shard exact union verification)",
    )
    save()
    print(json.dumps({k: v for k, v in metadata.items() if k != "observed"}, indent=2))
    print("GMD_SHARD_INSPECT_SUBSET_PASS")


def _render_markdown_summary(report: dict) -> str:
    lines = [
        f"## GMD Sharding Union Verification ({report['shard_count']} shards / `{report['sharding_mode']}`)",
        "",
        f"- **sample_status**: `{report['sample_status']}`",
        f"- **reason**: `{report['reason']}`",
        f"- **exact_union_match**: `{report['exact_union_match']}` "
        f"({report['total_tests']} / {report['expected_count']})",
        f"- **failures / errors / skipped**: "
        f"`{report['total_failures']}` / `{report['total_errors']}` / `{report['total_skipped']}`",
    ]
    if report.get("sum_gmd_duration_seconds") is not None:
        lines.append(
            f"- **GMD step duration (max / sum / min)**: "
            f"`{report['max_gmd_duration_seconds']}s` / "
            f"`{report['sum_gmd_duration_seconds']}s` / "
            f"`{report['min_gmd_duration_seconds']}s`"
        )
    if report.get("min_shard_tests") is not None:
        lines.append(
            f"- **shard test count (min / max / spread / max:min)**: "
            f"`{report['min_shard_tests']}` / `{report['max_shard_tests']}` / "
            f"`{report['test_count_spread']}` / `{report['max_to_min_test_ratio']}`"
        )
    lines.extend(
        [
            "",
            "| shard | status | gmd_outcome | tests | failures | errors | skipped | xml_time_s | gmd_dur_s |",
            "| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |",
        ]
    )
    for shard in report["shards"]:
        lines.append(
            f"| {shard['shard_index']}/{report['shard_count']} "
            f"| `{shard['status']}` "
            f"| `{shard.get('gmd_outcome')}` "
            f"| {shard.get('tests') if shard.get('tests') is not None else '-'} "
            f"| {shard.get('failures') if shard.get('failures') is not None else '-'} "
            f"| {shard.get('errors') if shard.get('errors') is not None else '-'} "
            f"| {shard.get('skipped') if shard.get('skipped') is not None else '-'} "
            f"| {shard.get('xml_time_seconds') if shard.get('xml_time_seconds') is not None else '-'} "
            f"| {shard.get('gmd_duration_seconds') if shard.get('gmd_duration_seconds') is not None else '-'} |"
        )
    if report["duplicate_identities"]:
        lines.append(f"\n- **duplicate_identities ({len(report['duplicate_identities'])})**: "
                     + ", ".join(report["duplicate_identities"][:10]))
    if report["missing_identities"]:
        lines.append(f"\n- **missing_identities ({len(report['missing_identities'])})**: "
                     + ", ".join(report["missing_identities"][:10]))
    if report["unexpected_identities"]:
        lines.append(f"\n- **unexpected_identities ({len(report['unexpected_identities'])})**: "
                     + ", ".join(report["unexpected_identities"][:10]))
    return "\n".join(lines) + "\n"


def command_verify_union(args: argparse.Namespace) -> None:
    if args.shard_count not in ALLOWED_SHARD_COUNTS:
        fail("GMD_SHARD_INVALID_COUNT", str(args.shard_count))
    if args.sharding_mode not in ALLOWED_MODES:
        fail("GMD_SHARD_INVALID_MODE", args.sharding_mode)

    manifest = SUITES.validate_manifest(args.manifest)
    receipt = SUITES.receipt_payload(manifest, TARGET_LANE)
    expected = receipt["expected"]
    expected_counter = Counter(expected)

    report: dict = {
        "schema_version": 1,
        "lane": TARGET_LANE,
        "shard_count": args.shard_count,
        "sharding_mode": args.sharding_mode,
        "expected_count": len(expected),
        "sha": args.expected_sha or os.environ.get("GITHUB_SHA"),
        "run_id": args.expected_run_id or os.environ.get("GITHUB_RUN_ID"),
        "run_attempt": args.expected_run_attempt or os.environ.get("GITHUB_RUN_ATTEMPT"),
        "shard_job_result": args.shard_job_result,
        "sample_status": "infra-invalid",
        "reason": "incomplete",
        "exact_union_match": False,
        "total_tests": 0,
        "total_failures": 0,
        "total_errors": 0,
        "total_skipped": 0,
        "duplicate_identities": [],
        "missing_identities": [],
        "unexpected_identities": [],
        "shards": [],
    }

    def save() -> None:
        args.verification_out.parent.mkdir(parents=True, exist_ok=True)
        args.verification_out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        if args.summary_out:
            args.summary_out.parent.mkdir(parents=True, exist_ok=True)
            args.summary_out.write_text(_render_markdown_summary(report), encoding="utf-8")

    all_actual: list[str] = []
    seen_in_shard: dict[str, list[int]] = defaultdict(list)
    infra_errors: list[str] = []

    for idx in range(args.shard_count):
        shard_dir = args.artifacts_dir / f"android-17-gmd-shard-{idx}-of-{args.shard_count}"
        shard_entry: dict = {
            "shard_index": idx,
            "artifact_dir": shard_dir.name,
            "status": "infra-invalid",
            "reason": None,
            "gmd_outcome": None,
            "tests": None,
            "failures": None,
            "errors": None,
            "skipped": None,
            "xml_time_seconds": None,
            "gmd_duration_seconds": None,
            "job_elapsed_seconds": None,
        }
        report["shards"].append(shard_entry)

        if not shard_dir.is_dir():
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_ARTIFACT_MISSING"
            infra_errors.append(f"shard {idx}: artifact missing")
            continue

        metadata_path = shard_dir / "shard-metadata.json"
        if not metadata_path.is_file():
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_METADATA_MISSING"
            infra_errors.append(f"shard {idx}: metadata missing")
            continue

        try:
            meta = json.loads(metadata_path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_METADATA_INVALID"
            infra_errors.append(f"shard {idx}: metadata invalid JSON")
            continue

        shard_entry["gmd_outcome"] = meta.get("gmd_outcome")
        shard_entry["gmd_duration_seconds"] = meta.get("gmd_duration_seconds")
        shard_entry["job_elapsed_seconds"] = meta.get("job_elapsed_seconds")

        if (
            meta.get("shard_index") != idx
            or meta.get("shard_count") != args.shard_count
            or meta.get("sharding_mode") != args.sharding_mode
        ):
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_METADATA_MISMATCH"
            infra_errors.append(f"shard {idx}: metadata identity mismatch")
            continue

        if args.expected_sha and meta.get("sha") != args.expected_sha:
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_SHA_MISMATCH"
            infra_errors.append(f"shard {idx}: sha mismatch")
            continue
        if args.expected_run_id and str(meta.get("run_id")) != str(args.expected_run_id):
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_RUN_MISMATCH"
            infra_errors.append(f"shard {idx}: run_id mismatch")
            continue
        if args.expected_run_attempt and str(meta.get("run_attempt")) != str(args.expected_run_attempt):
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_ATTEMPT_MISMATCH"
            infra_errors.append(f"shard {idx}: run_attempt mismatch")
            continue

        if meta.get("shard_integrity_status") not in ("valid_subset", "valid_subset_red"):
            shard_entry["reason"] = meta.get("reason") or "ANDROID_TEST_SUITE_SHARD_INFRA_INVALID"
            infra_errors.append(f"shard {idx}: {shard_entry['reason']}")
            continue

        xml_root_dir = shard_dir / "xml"
        expected_xml = xml_root_dir / EXPECTED_XML_RELPATH
        xml_files = sorted(xml_root_dir.rglob("TEST-*.xml")) if xml_root_dir.exists() else []
        if xml_files != [expected_xml] or not expected_xml.is_file():
            shard_entry["reason"] = "ANDROID_TEST_SUITE_FRESH_XML_REQUIRED"
            infra_errors.append(f"shard {idx}: XML missing or unexpected files")
            continue

        parsed = parse_and_validate_xml(expected_xml)
        for key in ("tests", "failures", "errors", "skipped", "xml_time_seconds"):
            if key in parsed:
                shard_entry[key] = parsed[key]

        if not parsed["ok"]:
            shard_entry["reason"] = parsed["error"]
            infra_errors.append(f"shard {idx}: {parsed['error']}")
            continue

        if sorted(meta.get("observed", [])) != parsed["observed"]:
            shard_entry["reason"] = "ANDROID_TEST_SUITE_SHARD_OBSERVED_DRIFT"
            infra_errors.append(f"shard {idx}: metadata observed != XML observed")
            continue

        shard_entry["status"] = "valid_subset_red" if (parsed["failures"] or parsed["errors"]) else "valid_subset"
        shard_entry["reason"] = "ok"

        report["total_tests"] += parsed["tests"]
        report["total_failures"] += parsed["failures"]
        report["total_errors"] += parsed["errors"]
        report["total_skipped"] += parsed["skipped"]

        for identity in parsed["observed"]:
            all_actual.append(identity)
            seen_in_shard[identity].append(idx)

    shard_test_counts = [s["tests"] for s in report["shards"] if s["tests"] is not None]
    if shard_test_counts:
        min_tests = min(shard_test_counts)
        max_tests = max(shard_test_counts)
        report["min_shard_tests"] = min_tests
        report["max_shard_tests"] = max_tests
        report["test_count_spread"] = max_tests - min_tests
        report["max_to_min_test_ratio"] = round(max_tests / min_tests, 3) if min_tests > 0 else None

    gmd_durations = [s["gmd_duration_seconds"] for s in report["shards"] if s["gmd_duration_seconds"] is not None]
    if len(gmd_durations) == args.shard_count:
        report["min_gmd_duration_seconds"] = min(gmd_durations)
        report["max_gmd_duration_seconds"] = max(gmd_durations)
        report["sum_gmd_duration_seconds"] = sum(gmd_durations)

    duplicates = sorted(identity for identity, shard_ids in seen_in_shard.items() if len(shard_ids) > 1)
    actual_set = set(all_actual)
    expected_set = set(expected)
    missing = sorted(expected_set - actual_set)
    unexpected = sorted(actual_set - expected_set)

    report["duplicate_identities"] = duplicates
    report["missing_identities"] = missing
    report["unexpected_identities"] = unexpected
    report["exact_union_match"] = (
        not infra_errors
        and not duplicates
        and Counter(all_actual) == expected_counter
    )

    if infra_errors:
        report["sample_status"] = "infra-invalid"
        report["reason"] = "ANDROID_TEST_SUITE_SHARD_INFRA_INVALID"
        report["infra_errors"] = infra_errors
        save()
        fail("ANDROID_TEST_SUITE_SHARD_INFRA_INVALID", "; ".join(infra_errors))

    if duplicates:
        report["sample_status"] = "infra-invalid"
        report["reason"] = "ANDROID_TEST_SUITE_SHARD_DUPLICATE"
        save()
        fail("ANDROID_TEST_SUITE_SHARD_DUPLICATE", f"{len(duplicates)} duplicate identities")

    if not report["exact_union_match"]:
        report["sample_status"] = "infra-invalid"
        report["reason"] = "ANDROID_TEST_SUITE_INVENTORY_MISMATCH"
        save()
        fail(
            "ANDROID_TEST_SUITE_INVENTORY_MISMATCH",
            f"missing={len(missing)}, unexpected={len(unexpected)}",
        )

    report["sample_status"] = "valid"
    if report["total_failures"] or report["total_errors"]:
        report["reason"] = "complete fresh sharded XMLs with exact 275 union (test failure/error)"
        save()
        fail(
            "ANDROID_TEST_SUITE_TEST_FAILURE",
            f"failures={report['total_failures']}, errors={report['total_errors']}",
        )

    if args.shard_job_result and args.shard_job_result != "success":
        report["reason"] = f"complete exact 275 union but shard job result was {args.shard_job_result}"
        save()
        fail("ANDROID_TEST_SUITE_SHARD_JOB_FAILED", args.shard_job_result)

    report["reason"] = "complete fresh sharded XMLs with exact 275 union"
    save()
    print(json.dumps(report, indent=2))
    print("ANDROID_TEST_SUITE_SHARD_UNION_PASS")


def _parse_iso(ts: str) -> datetime:
    return datetime.fromisoformat(ts.replace("Z", "+00:00"))


def command_summarize_jobs(args: argparse.Namespace) -> None:
    """GitHub Actions runs/{id}/jobs の JSON から wall 時間・合計 job 時間・待ち時間を集計する。"""
    payload = json.loads(args.jobs_json.read_text(encoding="utf-8"))
    jobs = payload["jobs"] if isinstance(payload, dict) and "jobs" in payload else payload
    if not isinstance(jobs, list) or not jobs:
        fail("GMD_SHARD_JOBS_JSON_EMPTY")

    shard_jobs = [job for job in jobs if "shard " in str(job.get("name", ""))]
    if not shard_jobs:
        fail("GMD_SHARD_JOBS_NOT_FOUND")

    created_times = [_parse_iso(j["created_at"]) for j in jobs if j.get("created_at")]
    started_times = [_parse_iso(j["started_at"]) for j in jobs if j.get("started_at")]
    completed_times = [_parse_iso(j["completed_at"]) for j in jobs if j.get("completed_at")]
    if not created_times or not started_times or not completed_times:
        fail("GMD_SHARD_JOBS_INCOMPLETE_TIMESTAMPS")

    run_wall_from_created_min = round((max(completed_times) - min(created_times)).total_seconds() / 60.0, 2)
    run_wall_from_started_min = round((max(completed_times) - min(started_times)).total_seconds() / 60.0, 2)

    shard_rows = []
    sum_shard_job_sec = 0.0
    for job in sorted(shard_jobs, key=lambda j: j.get("name", "")):
        c_at = _parse_iso(job["created_at"])
        s_at = _parse_iso(job["started_at"])
        e_at = _parse_iso(job["completed_at"])
        wait_sec = max(0.0, (s_at - c_at).total_seconds())
        dur_sec = max(0.0, (e_at - s_at).total_seconds())
        sum_shard_job_sec += dur_sec
        shard_rows.append(
            {
                "name": job["name"],
                "conclusion": job.get("conclusion"),
                "queue_wait_seconds": round(wait_sec, 1),
                "job_duration_seconds": round(dur_sec, 1),
                "job_duration_minutes": round(dur_sec / 60.0, 2),
            }
        )

    all_job_dur_sec = sum(
        max(0.0, (_parse_iso(j["completed_at"]) - _parse_iso(j["started_at"])).total_seconds())
        for j in jobs
        if j.get("started_at") and j.get("completed_at")
    )
    shard_dur_values = [r["job_duration_minutes"] for r in shard_rows]
    summary = {
        "shard_count": len(shard_rows),
        "wall_from_created_minutes": run_wall_from_created_min,
        "wall_from_started_minutes": run_wall_from_started_min,
        "sum_shard_job_minutes": round(sum_shard_job_sec / 60.0, 2),
        "sum_all_job_minutes": round(all_job_dur_sec / 60.0, 2),
        "max_shard_job_minutes": max(shard_dur_values),
        "min_shard_job_minutes": min(shard_dur_values),
        "max_queue_wait_seconds": max(r["queue_wait_seconds"] for r in shard_rows),
        "delta_vs_smoke_baseline_minutes": round(run_wall_from_started_min - BASELINE_SMOKE_MIN, 2),
        "delta_vs_non_quarantined_baseline_minutes": round(
            run_wall_from_started_min - BASELINE_NON_QUARANTINED_MIN, 2
        ),
        "baseline_minutes": {
            "pr_smoke_median": BASELINE_SMOKE_MIN,
            "main_non_quarantined_median": BASELINE_NON_QUARANTINED_MIN,
        },
        "shards": shard_rows,
    }
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, indent=2))


def command_shard_classes(args: argparse.Namespace) -> None:
    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    partitions = plan.get("class_partitions")
    if not isinstance(partitions, list):
        fail("GMD_SHARD_PLAN_INVALID")
    match = [p for p in partitions if p.get("shard_index") == args.shard_index]
    if len(match) != 1 or not match[0].get("classes"):
        fail("GMD_SHARD_PARTITION_NOT_FOUND", str(args.shard_index))
    print(",".join(match[0]["classes"]))


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", type=Path, default=SUITES.DEFAULT_MANIFEST)
    sub = parser.add_subparsers(dest="command", required=True)

    p_plan = sub.add_parser("plan")
    p_plan.add_argument("--event-name", required=True)
    p_plan.add_argument("--event-action", default="")
    p_plan.add_argument("--added-label", default="")
    p_plan.add_argument("--pr-labels-json", default="[]")
    p_plan.add_argument("--input-shard-count", default="")
    p_plan.add_argument("--input-sharding-mode", default="")
    p_plan.add_argument("--plan-out", type=Path)
    p_plan.add_argument("--github-output", type=Path)
    p_plan.set_defaults(func=command_plan)

    p_classes = sub.add_parser("shard-classes")
    p_classes.add_argument("--plan", type=Path, required=True)
    p_classes.add_argument("--shard-index", type=int, required=True)
    p_classes.set_defaults(func=command_shard_classes)

    p_inspect = sub.add_parser("inspect-shard")
    p_inspect.add_argument("--shard-index", type=int, required=True)
    p_inspect.add_argument("--shard-count", type=int, required=True)
    p_inspect.add_argument("--sharding-mode", choices=ALLOWED_MODES, required=True)
    p_inspect.add_argument("--started-at", type=Path, required=True)
    p_inspect.add_argument("--finished-at", type=Path)
    p_inspect.add_argument("--job-started-at", type=Path)
    p_inspect.add_argument("--gmd-outcome", default="unknown")
    p_inspect.add_argument(
        "--results-dir",
        type=Path,
        default=ROOT / "app/build/outputs/androidTest-results/managedDevice",
    )
    p_inspect.add_argument("--metadata-out", type=Path, required=True)
    p_inspect.set_defaults(func=command_inspect_shard)

    p_union = sub.add_parser("verify-union")
    p_union.add_argument("--shard-count", type=int, required=True)
    p_union.add_argument("--sharding-mode", choices=ALLOWED_MODES, required=True)
    p_union.add_argument("--artifacts-dir", type=Path, required=True)
    p_union.add_argument("--expected-sha", default="")
    p_union.add_argument("--expected-run-id", default="")
    p_union.add_argument("--expected-run-attempt", default="")
    p_union.add_argument("--shard-job-result", default="")
    p_union.add_argument("--verification-out", type=Path, required=True)
    p_union.add_argument("--summary-out", type=Path)
    p_union.set_defaults(func=command_verify_union)

    p_sum = sub.add_parser("summarize-jobs")
    p_sum.add_argument("--jobs-json", type=Path, required=True)
    p_sum.add_argument("--out", type=Path)
    p_sum.set_defaults(func=command_summarize_jobs)

    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
