"""Summarize one Phase 1 run without sending WAV or captions off-device."""

import argparse
import csv
import hashlib
import json
import math
import re
import wave
from collections import Counter
from zipfile import ZipFile


def read_csv(path):
    with open(path, encoding="utf-8-sig", newline="") as file:
        return list(csv.DictReader(file))


def p95(values):
    return round(sorted(values)[math.ceil(len(values) * 0.95) - 1], 1) if values else None


def union_length(ranges):
    total = end = 0
    for start, stop in sorted(ranges):
        total += max(0, stop - max(start, end))
        end = max(end, stop)
    return total


def words(text):
    return re.findall(r"[^\W_]+(?:['’][^\W_]+)*", text.casefold())


def edit_distance(first, second):
    row = list(range(len(second) + 1))
    for i, word in enumerate(first, 1):
        new_row = [i]
        for j, other in enumerate(second, 1):
            new_row.append(min(row[j] + 1, new_row[j - 1] + 1, row[j - 1] + (word != other)))
        row = new_row
    return row[-1]


def indexed(events, kind):
    return {e["id"]: e for e in events if e["event"] == kind and "id" in e}


def source_ids(translation):
    return translation.get("source_ids", [translation["id"]])


def evaluate(events, gold, matches, samples):
    asr, mt = indexed(events, "asr_final"), indexed(events, "mt_final")
    first = next((e for e in events if e["event"] == "input_start"), None)
    metadata = next((e for e in events if e["event"] == "run"), {})
    if not first or not metadata.get("paced_wav"):
        raise ValueError("正解時刻での遅延評価は実時間WAV入力だけに対応します")
    truth = {}
    for row in gold:
        identifier = row["id"]
        start, end = int(row["start"]), int(row["end"])
        if identifier in truth or not 0 <= start < end <= samples:
            raise ValueError(f"正解区間IDまたは時刻が不正: {row}")
        truth[identifier] = (start, end, row["en"])
    total = sum(end - start for start, end, _ in truth.values())
    if not total or union_length((s, e) for s, e, _ in truth.values()) != total:
        raise ValueError("正解発話区間は空でなく、重複できません")
    by_caption = {}
    for row in matches:
        identifier = int(row["caption_id"])
        start, end = int(row["start"]), int(row["end"])
        lower, upper, _ = truth[row["gold_id"]]
        if identifier not in asr or not lower <= start < end <= upper:
            raise ValueError(f"対応するASR IDまたは発話範囲が不正: {row}")
        by_caption.setdefault(identifier, []).append((start, end))

    by_translation = {
        i: [r for source in source_ids(translation) for r in by_caption.get(source, [])]
        for i, translation in mt.items()
    }

    def coverage(captions, ranges=by_caption):
        count = union_length(r for i in captions for r in ranges.get(i, []))
        return round(100 * count / total, 2)

    def delay_ms(kind, boundary, ranges=by_caption):
        return [
            (row["ns"] - first["ns"] - sample * 62_500) / 1e6
            for i, row in indexed(events, kind).items() if ranges.get(i)
            for sample in [boundary(x for pair in ranges[i] for x in pair)]
        ]

    reference = words(" ".join(en for _, _, en in sorted(truth.values())))
    actual = words(" ".join(asr[i]["en"] for i in sorted(asr)))
    asr_end = delay_ms("asr_draw", max)
    ja_end = delay_ms("mt_draw", max, by_translation)
    return {
        "wer_pct": round(100 * edit_distance(reference, actual) / len(reference), 2) if reference else None,
        "asr_confirmed_coverage_pct": coverage(asr),
        "mt_completed_coverage_pct": coverage(mt, by_translation),
        "asr_drawn_coverage_pct": coverage(indexed(events, "asr_draw")),
        "mt_drawn_coverage_pct": coverage(indexed(events, "mt_draw"), by_translation),
        "p95_gold_end_to_en_draw_ms": p95(asr_end),
        "p95_gold_end_to_ja_draw_ms": p95(ja_end),
        "p95_gold_start_to_ja_draw_ms": p95(delay_ms("mt_draw", min, by_translation)),
        "matched_en_draw_count": len(asr_end),
        "matched_ja_draw_count": len(ja_end),
        "p95_gold_end_to_asr_event_ms": p95(delay_ms("asr_final", max)),
        "p95_gold_end_to_mt_event_ms": p95(delay_ms("mt_final", max, by_translation)),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", help="アプリから出力したZIP")
    parser.add_argument("--gold", help="id,start,end,en のCSV")
    parser.add_argument("--matches", help="caption_id,gold_id,start,end のCSV")
    args = parser.parse_args()
    if bool(args.gold) != bool(args.matches):
        parser.error("--gold と --matches は一緒に指定します")
    digest = hashlib.sha256()
    samples = 0
    with ZipFile(args.run) as archive:
        events = [json.loads(line) for line in archive.read("events.jsonl").decode("utf-8").splitlines()]
        if "audio.wav" in archive.namelist():
            with archive.open("audio.wav") as file, wave.open(file) as audio:
                samples = audio.getnframes()
                while pcm := audio.readframes(65536):
                    digest.update(pcm)
    health = [e for e in events if e["event"] == "health"]
    mt_start = [e for e in events if e["event"] == "mt_start"]
    mt_final = indexed(events, "mt_final")
    gaps = [e for e in events if e["event"] == "asr_gap"]
    half = samples // 2
    input_end = next((e["ns"] for e in events if e["event"] == "input_end"), None)
    asr_drained = next((e for e in events if e["event"] == "asr_drained"), None)
    audio_end = input_end if input_end is not None else 0
    audio_start = next((e["ns"] for e in events if e["event"] == "input_start"), audio_end)
    mt_after_input = [e["ns"] - input_end for e in mt_final.values()
                      if input_end is not None and e["ns"] > input_end]
    engines = next((e for e in events if e["event"] == "active_engines"), None)
    report = {
        "run": next((e for e in events if e["event"] == "run"), None),
        "active_engines": engines,
        "wav_samples": samples,
        "pcm_sha256": digest.hexdigest() if samples else None,
        "errors": [e for e in events if e["event"] in ("input_error", "recording_error", "model_error", "asr_error")],
        "final_en": len(indexed(events, "asr_final")),
        "asr_processed_samples": asr_drained["processed_samples"] if asr_drained else None,
        "asr_drain_after_input_end_ms": (
            round((asr_drained["ns"] - input_end) / 1e6, 1) if asr_drained and input_end is not None else None
        ),
        "final_ja": len(mt_final),
        "en_covered_by_mt": len({i for translation in mt_final.values() for i in source_ids(translation)}),
        "mt_final_after_input_end": len(mt_after_input),
        "mt_last_final_after_input_end_ms": round(max(mt_after_input) / 1e6, 1) if mt_after_input else None,
        "asr_skipped_or_reset_ms": round(union_length((e["start"], e["end"]) for e in gaps) / 16, 1),
        "asr_gap_reasons": Counter(e["reason"] for e in gaps),
        "mt_missing_reasons": Counter(e["reason"] for e in events if e["event"] == "mt_missing"),
        "over_8s": sum(e["event"] == "boundary_violation" for e in events),
        "peak_sampled_pss_kib": max((e["pss_kib"] for e in health), default=None),
        "peak_sampled_native_heap_bytes": max((e["native_heap_bytes"] for e in health), default=None),
        "peak_thermal_status": max((e["thermal_status"] for e in health), default=None),
        "battery_pct_first_last": [health[0]["battery_pct"], health[-1]["battery_pct"]] if health else None,
        "mt_queue_p95_ms_first_half": p95([e["queue_ns"] / 1e6 for e in mt_start if e["ns"] < (audio_start + audio_end) / 2]),
        "mt_queue_p95_ms_second_half": p95([e["queue_ns"] / 1e6 for e in mt_start if e["ns"] >= (audio_start + audio_end) / 2]),
        "pss_peak_kib_first_half": max((e["pss_kib"] for e in health if e["sample"] < half), default=None),
        "pss_peak_kib_second_half": max((e["pss_kib"] for e in health if e["sample"] >= half), default=None),
    }
    if args.gold:
        report["gold_metrics"] = evaluate(events, read_csv(args.gold), read_csv(args.matches), samples)
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
