#!/usr/bin/env python3
"""non-quarantined lane を分割数3の GMD shard で実行した結果を照合する。

実行の authority は AndroidJUnitRunner の numShards / shardIndex です。この script は
selector を生成せず、静的 suite manifest から各 shard の期待 identity 集合を求めて
runner の fresh XML と照合するだけです。shard 単体の部分一致では合格にせず、
全 shard の和集合が non-quarantined の期待集合と exact に一致し、shard 間の重複・欠落・
余剰がないことを verify-union で確認します。
"""
from __future__ import annotations

import argparse
from collections import Counter
import importlib.util
import json
import os
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
CHECK_SUITES_SCRIPT = ROOT / "scripts/check-android-test-suites.py"
LANE = "non-quarantined"
SHARD_COUNT = 3
EXPECTED_DEVICE = "_app_pixel9Api37DebugAndroidTest"
EXPECTED_XML_RELPATH = Path("debug/pixel9Api37/TEST-pixel9Api37.xml")
ARTIFACT_PREFIX = "android-17-gmd-non-quarantined-shard-"
COUNTERS = ("tests", "failures", "errors", "skipped")


def _load_suites_module():
    spec = importlib.util.spec_from_file_location("check_android_test_suites", CHECK_SUITES_SCRIPT)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Could not load {CHECK_SUITES_SCRIPT}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


SUITES = _load_suites_module()


def fail(code: str, detail: str | None = None):
    print(f"{code}: {detail}" if detail else code, file=sys.stderr)
    raise SystemExit(1)


def artifact_name(shard_index: int, run_attempt: str | int) -> str:
    return f"{ARTIFACT_PREFIX}{shard_index}-of-{SHARD_COUNT}-attempt-{run_attempt}"


def java_string_hash(value: str) -> int:
    """java.lang.String#hashCode と同じ 32bit 符号付き整数を返す。"""
    data = value.encode("utf-16-be")
    result = 0
    for offset in range(0, len(data), 2):
        result = (31 * result + (data[offset] << 8 | data[offset + 1])) & 0xFFFFFFFF
    return result - (1 << 32) if result >= 1 << 31 else result


def runner_shard_index(identity: str, shard_count: int = SHARD_COUNT) -> int:
    """AndroidJUnitRunner の ShardingFilter が identity を割り当てる shard を返す。

    JUnit4 の test Description の uniqueId は `method(class)` で、ShardingFilter は
    `Math.abs(description.hashCode()) % numShards == shardIndex` で選びます。
    """
    cls, method = identity.split("#", 1)
    hashed = java_string_hash(f"{method}({cls})")
    if hashed == -(1 << 31):
        # Java の Math.abs(Integer.MIN_VALUE) は負のままで、% も負になりどの shard にも入らない。
        return -((1 << 31) % shard_count)
    return abs(hashed) % shard_count


def shard_plan(manifest: dict) -> dict:
    """静的 manifest から分割数3の期待 identity 集合を求め、分割の完全性を検査する。"""
    receipt = SUITES.receipt_payload(manifest, LANE)
    expected = receipt["expected"]
    quarantine = set(manifest["quarantine"]["expected"])
    if len(expected) != receipt["expected_count"] or len(set(expected)) != len(expected):
        fail("ANDROID_TEST_SHARD_PLAN_RECEIPT_INVALID")
    shards: list[list[str]] = [[] for _ in range(SHARD_COUNT)]
    for identity in expected:
        index = runner_shard_index(identity)
        if not 0 <= index < SHARD_COUNT:
            fail("ANDROID_TEST_SHARD_PLAN_INDEX_INVALID", identity)
        shards[index].append(identity)
    union = [identity for values in shards for identity in values]
    if Counter(union) != Counter(expected) or set(union) & quarantine:
        fail("ANDROID_TEST_SHARD_PLAN_PARTITION_INVALID")
    if any(not values for values in shards):
        fail("ANDROID_TEST_SHARD_PLAN_EMPTY_SHARD")
    return {
        "schema_version": 1,
        "lane": LANE,
        "shard_count": SHARD_COUNT,
        "expected_count": receipt["expected_count"],
        "shards": [
            {"shard_index": index, "expected_count": len(values), "expected": sorted(values)}
            for index, values in enumerate(shards)
        ],
    }


def parse_xml(path: Path) -> dict:
    """runner XML の構文・counter・device・skipped を検査し、identity を返す。"""
    result: dict = {"ok": False, "error": "ANDROID_TEST_SUITE_INVALID_XML", "observed": []}
    try:
        raw = path.read_text(encoding="utf-8-sig")
    except (OSError, UnicodeError):
        return result
    if "<!DOCTYPE" in raw.upper() or "<!ENTITY" in raw.upper():
        return result
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        return result

    def counts(cases: list[ET.Element]) -> dict:
        return {
            "tests": len(cases),
            "failures": sum(len(case.findall("failure")) for case in cases),
            "errors": sum(len(case.findall("error")) for case in cases),
            "skipped": sum(len(case.findall("skipped")) for case in cases),
        }

    cases = root.findall(".//testcase")
    result.update(counts(cases))
    result["observed"] = sorted(f'{case.get("classname")}#{case.get("name")}' for case in cases)

    def mismatched(element: ET.Element, values: dict) -> bool:
        return any(
            not re.fullmatch(r"[0-9]+", element.get(key, "")) or int(element.get(key)) != values[key]
            for key in COUNTERS
        )

    if root.tag != "testsuites" or mismatched(root, result):
        result["error"] = "ANDROID_TEST_SUITE_COUNTER_MISMATCH"
        return result
    suites = root.findall("testsuite")
    if not suites or any(mismatched(suite, counts(suite.findall("testcase"))) for suite in suites):
        result["error"] = "ANDROID_TEST_SUITE_INCOMPLETE_COUNTERS"
        return result
    devices = root.findall('.//property[@name="device"]')
    if not devices or any(device.get("value") != EXPECTED_DEVICE for device in devices):
        result["error"] = "ANDROID_TEST_SUITE_DEVICE_MISMATCH"
        return result
    if result["tests"] == 0:
        # 実行0件は結果ではなくハーネス不成立として扱う。
        result["error"] = "ANDROID_TEST_SHARD_ZERO_TESTS"
        return result
    if result["skipped"]:
        result["error"] = "ANDROID_TEST_SUITE_SKIPPED"
        return result
    result.update(ok=True, error=None)
    return result


def read_epoch(path: Path | None) -> int | None:
    if path is None or not path.is_file():
        return None
    try:
        value = int(path.read_text(encoding="utf-8").strip())
    except (OSError, ValueError):
        return None
    return value if value > 0 else None


def write_json(path: Path, payload: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")


def check_shard_args(shard_count: int, shard_index: int | None = None) -> None:
    if shard_count != SHARD_COUNT:
        fail("ANDROID_TEST_SHARD_COUNT_MISMATCH", f"{shard_count} != {SHARD_COUNT}")
    if shard_index is not None and not 0 <= shard_index < SHARD_COUNT:
        fail("ANDROID_TEST_SHARD_INDEX_INVALID", f"{shard_index}/{SHARD_COUNT}")


def command_plan(args: argparse.Namespace) -> None:
    plan = shard_plan(SUITES.validate_manifest(args.manifest))
    if args.plan_out:
        write_json(args.plan_out, plan)
    print(json.dumps({
        **{k: v for k, v in plan.items() if k != "shards"},
        "shard_expected_counts": [shard["expected_count"] for shard in plan["shards"]],
    }, indent=2))
    print("ANDROID_TEST_SHARD_PLAN_PASS")


def command_inspect_shard(args: argparse.Namespace) -> None:
    check_shard_args(args.shard_count, args.shard_index)
    plan = shard_plan(SUITES.validate_manifest(args.manifest))
    expected = plan["shards"][args.shard_index]["expected"]
    started = read_epoch(args.started_at)
    finished = read_epoch(args.finished_at)
    metadata: dict = {
        "schema_version": 1,
        "lane": LANE,
        "shard_index": args.shard_index,
        "shard_count": SHARD_COUNT,
        "expected_count": len(expected),
        "expected": expected,
        "gmd_outcome": args.gmd_outcome,
        "started_at": started,
        "finished_at": finished,
        "gmd_duration_seconds": finished - started if started and finished and finished >= started else None,
        "sha": os.environ.get("GITHUB_SHA"),
        "run_id": os.environ.get("GITHUB_RUN_ID"),
        "run_attempt": os.environ.get("GITHUB_RUN_ATTEMPT"),
        "shard_status": "infra-invalid",
        "reason": "XML missing/incomplete",
        "tests": None,
        "failures": None,
        "errors": None,
        "skipped": None,
        "observed": [],
        "note": "shard 単体の検査のみ。exact 276 union は verify-union で確認する",
    }

    def reject(code: str) -> None:
        metadata["reason"] = code
        write_json(args.metadata_out, metadata)
        fail(code)

    write_json(args.metadata_out, metadata)
    if started is None:
        reject("ANDROID_TEST_SUITE_STARTED_AT_INVALID")
    expected_file = args.results_dir / EXPECTED_XML_RELPATH
    files = sorted(args.results_dir.rglob("TEST-*.xml")) if args.results_dir.exists() else []
    if files != [expected_file] or not expected_file.is_file() or expected_file.stat().st_mtime < started:
        reject("ANDROID_TEST_SUITE_FRESH_XML_REQUIRED")
    parsed = parse_xml(expected_file)
    for key in (*COUNTERS, "observed"):
        if key in parsed:
            metadata[key] = parsed[key]
    if not parsed["ok"]:
        reject(parsed["error"])
    if Counter(parsed["observed"]) != Counter(expected):
        metadata["missing"] = sorted(set(expected) - set(parsed["observed"]))
        metadata["unexpected"] = sorted(set(parsed["observed"]) - set(expected))
        reject("ANDROID_TEST_SHARD_INVENTORY_MISMATCH")
    if parsed["failures"] or parsed["errors"]:
        metadata.update(shard_status="valid-red", reason="fresh shard XML with exact shard inventory and test failure")
        write_json(args.metadata_out, metadata)
        fail("ANDROID_TEST_SUITE_TEST_FAILURE")
    metadata.update(shard_status="valid", reason="fresh shard XML with exact shard inventory")
    write_json(args.metadata_out, metadata)
    print(json.dumps({k: v for k, v in metadata.items() if k not in ("expected", "observed")}, indent=2))
    print("ANDROID_TEST_SHARD_EXACT_IDENTITIES_PASS")


def parse_run_attempt(value: object) -> int | None:
    """GitHub Actions の run attempt は 1 から始まる正の整数。"""
    text = str(value)
    if not re.fullmatch(r"[1-9][0-9]*", text):
        return None
    try:
        return int(text)
    except ValueError:
        return None


def render_summary(report: dict) -> str:
    lines = [
        f"## Android 17 non-quarantined GMD（{report['shard_count']} shards）",
        "",
        f"- sample_status: `{report['sample_status']}`",
        f"- reason: `{report['reason']}`",
        f"- exact union: `{report['exact_union_match']}` ({report['tests']} / {report['expected_count']})",
        f"- failures / errors / skipped: `{report['failures']}` / `{report['errors']}` / `{report['skipped']}`",
        "",
        "| shard | status | gmd_outcome | run_attempt | expected | tests | failures | errors | skipped | gmd_duration_s |",
        "| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for shard in report["shards"]:
        cells = [shard.get(key) for key in ("run_attempt", "expected_count", *COUNTERS, "gmd_duration_seconds")]
        lines.append(
            f"| {shard['shard_index'] + 1}/{report['shard_count']} | `{shard['status']}` | "
            f"`{shard.get('gmd_outcome')}` | "
            + " | ".join("-" if cell is None else str(cell) for cell in cells) + " |"
        )
    for key in ("duplicate", "missing", "unexpected"):
        if report[key]:
            lines.append(f"\n- {key} ({len(report[key])}): " + ", ".join(report[key][:10]))
    for error in report.get("infra_errors", []):
        lines.append(f"\n- infra: {error}")
    return "\n".join(lines) + "\n"


def command_verify_union(args: argparse.Namespace) -> None:
    check_shard_args(args.shard_count)
    plan = shard_plan(SUITES.validate_manifest(args.manifest))
    expected = [identity for shard in plan["shards"] for identity in shard["expected"]]
    report: dict = {
        "schema_version": 1,
        "lane": LANE,
        "shard_count": SHARD_COUNT,
        "expected_count": plan["expected_count"],
        "sha": args.expected_sha,
        "run_id": args.expected_run_id,
        "run_attempt": args.expected_run_attempt,
        "shard_job_result": args.shard_job_result,
        "sample_status": "infra-invalid",
        "reason": "incomplete",
        "exact_union_match": False,
        "tests": 0,
        "failures": 0,
        "errors": 0,
        "skipped": 0,
        "duplicate": [],
        "missing": [],
        "unexpected": [],
        "shards": [],
    }

    def save() -> None:
        write_json(args.verification_out, report)
        if args.summary_out:
            args.summary_out.parent.mkdir(parents=True, exist_ok=True)
            args.summary_out.write_text(render_summary(report), encoding="utf-8")

    observed: list[str] = []
    infra_errors: list[str] = []
    expected_attempt = parse_run_attempt(args.expected_run_attempt)
    # 同名 artifact を download-artifact に選ばせない。ID には attempt の順序保証がない。
    # 名前の由来 attempt を先に選び、最新の内容が不正でも過去の成功へフォールバックしない。
    candidates: dict[int, dict[int, Path]] = {index: {} for index in range(SHARD_COUNT)}
    for path in sorted(args.artifacts_dir.glob(f"{ARTIFACT_PREFIX}*")):
        match = re.fullmatch(rf"{ARTIFACT_PREFIX}([0-9])-of-{SHARD_COUNT}-attempt-([1-9][0-9]*)", path.name)
        if not match or not path.is_dir():
            infra_errors.append("ANDROID_TEST_SHARD_ARTIFACT_NAME_INVALID")
            continue
        index = int(match.group(1))
        attempt = parse_run_attempt(match.group(2))
        if (index not in candidates or path.name != artifact_name(index, match.group(2))
                or expected_attempt is None or attempt is None or attempt > expected_attempt):
            infra_errors.append("ANDROID_TEST_SHARD_ARTIFACT_NAME_INVALID")
            continue
        candidates[index][attempt] = path

    for planned in plan["shards"]:
        index = planned["shard_index"]
        entry: dict = {"shard_index": index, "status": "infra-invalid", "reason": None,
                       "expected_count": planned["expected_count"], "gmd_outcome": None,
                       "run_attempt": None, "gmd_duration_seconds": None, **{key: None for key in COUNTERS}}
        report["shards"].append(entry)

        def reject(code: str) -> None:
            entry["reason"] = code
            infra_errors.append(f"shard {index + 1}/{SHARD_COUNT}: {code}")

        if not candidates[index]:
            reject("ANDROID_TEST_SHARD_METADATA_MISSING")
            continue
        selected_attempt = max(candidates[index])
        shard_dir = candidates[index][selected_attempt]
        entry["run_attempt"] = str(selected_attempt)
        try:
            meta = json.loads((shard_dir / "shard-metadata.json").read_text(encoding="utf-8"))
        except (OSError, ValueError):
            reject("ANDROID_TEST_SHARD_METADATA_MISSING")
            continue
        if not isinstance(meta, dict):
            reject("ANDROID_TEST_SHARD_METADATA_MISSING")
            continue
        entry["gmd_outcome"] = meta.get("gmd_outcome")
        entry["gmd_duration_seconds"] = meta.get("gmd_duration_seconds")
        artifact_attempt = parse_run_attempt(meta.get("run_attempt"))
        if (meta.get("shard_index"), meta.get("shard_count"), meta.get("lane")) != (index, SHARD_COUNT, LANE):
            reject("ANDROID_TEST_SHARD_METADATA_MISMATCH")
            continue
        # 失敗ジョブのみの再実行では成功済み shard の artifact が過去 attempt のまま残る。
        # 同一 SHA・同一 run_id の現在または過去 attempt に限って受け入れる。
        if ((str(meta.get("sha")), str(meta.get("run_id"))) != (args.expected_sha, args.expected_run_id)
                or artifact_attempt != selected_attempt):
            reject("ANDROID_TEST_SHARD_RUN_MISMATCH")
            continue
        if meta.get("shard_status") not in ("valid", "valid-red"):
            reject(meta.get("reason") or "ANDROID_TEST_SHARD_INFRA_INVALID")
            continue
        xml_dir = shard_dir / "xml"
        expected_xml = xml_dir / EXPECTED_XML_RELPATH
        if (sorted(xml_dir.rglob("TEST-*.xml")) if xml_dir.exists() else []) != [expected_xml]:
            reject("ANDROID_TEST_SUITE_FRESH_XML_REQUIRED")
            continue
        parsed = parse_xml(expected_xml)
        for key in COUNTERS:
            if key in parsed:
                entry[key] = parsed[key]
        if not parsed["ok"]:
            reject(parsed["error"])
            continue
        if parsed["observed"] != sorted(meta.get("observed") or []):
            reject("ANDROID_TEST_SHARD_OBSERVED_DRIFT")
            continue
        if Counter(parsed["observed"]) != Counter(planned["expected"]):
            reject("ANDROID_TEST_SHARD_INVENTORY_MISMATCH")
            continue
        entry.update(status="valid-red" if parsed["failures"] or parsed["errors"] else "valid", reason="ok")
        observed.extend(parsed["observed"])
        for key in COUNTERS:
            report[key] += parsed[key]

    counter = Counter(observed)
    report["duplicate"] = sorted(identity for identity, count in counter.items() if count > 1)
    report["missing"] = sorted(set(expected) - set(observed))
    report["unexpected"] = sorted(set(observed) - set(expected))
    report["exact_union_match"] = not infra_errors and counter == Counter(expected)
    if infra_errors:
        report.update(reason="ANDROID_TEST_SHARD_INFRA_INVALID", infra_errors=infra_errors)
        save()
        fail("ANDROID_TEST_SHARD_INFRA_INVALID", "; ".join(infra_errors))
    if not report["exact_union_match"] or report["tests"] != plan["expected_count"]:
        report["reason"] = "ANDROID_TEST_SUITE_INVENTORY_MISMATCH"
        save()
        fail("ANDROID_TEST_SUITE_INVENTORY_MISMATCH",
             f"duplicate={len(report['duplicate'])}, missing={len(report['missing'])}, "
             f"unexpected={len(report['unexpected'])}")
    report["sample_status"] = "valid"
    if report["failures"] or report["errors"]:
        report["reason"] = "complete fresh shard XMLs with exact union and test failure"
        save()
        fail("ANDROID_TEST_SUITE_TEST_FAILURE", f"failures={report['failures']}, errors={report['errors']}")
    if args.shard_job_result != "success":
        report["reason"] = f"exact union but shard job result was {args.shard_job_result}"
        save()
        fail("ANDROID_TEST_SHARD_JOB_FAILED", args.shard_job_result)
    report["reason"] = "complete fresh shard XMLs with exact union"
    save()
    print(json.dumps({k: v for k, v in report.items() if k != "shards"}, indent=2))
    print("ANDROID_TEST_SHARD_UNION_PASS")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", type=Path, default=SUITES.DEFAULT_MANIFEST)
    sub = parser.add_subparsers(dest="command", required=True)

    plan = sub.add_parser("plan")
    plan.add_argument("--plan-out", type=Path)
    plan.set_defaults(func=command_plan)

    inspect = sub.add_parser("inspect-shard")
    inspect.add_argument("--shard-index", type=int, required=True)
    inspect.add_argument("--shard-count", type=int, required=True)
    inspect.add_argument("--started-at", type=Path, required=True)
    inspect.add_argument("--finished-at", type=Path)
    inspect.add_argument("--gmd-outcome", default="unknown")
    inspect.add_argument("--results-dir", type=Path,
                         default=ROOT / "app/build/outputs/androidTest-results/managedDevice")
    inspect.add_argument("--metadata-out", type=Path, required=True)
    inspect.set_defaults(func=command_inspect_shard)

    union = sub.add_parser("verify-union")
    union.add_argument("--shard-count", type=int, required=True)
    union.add_argument("--artifacts-dir", type=Path, required=True)
    union.add_argument("--expected-sha", required=True)
    union.add_argument("--expected-run-id", required=True)
    union.add_argument("--expected-run-attempt", required=True)
    union.add_argument("--shard-job-result", required=True)
    union.add_argument("--verification-out", type=Path, required=True)
    union.add_argument("--summary-out", type=Path)
    union.set_defaults(func=command_verify_union)

    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
