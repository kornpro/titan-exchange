#!/usr/bin/env python3
"""지속 거래 CSV를 지정한 관측 구간으로 요약합니다. 누수 여부는 판정하지 않습니다."""
import argparse
import csv
import json
from pathlib import Path


def summarize(path, duration, window):
    with path.open() as source:
        rows = list(csv.DictReader(source))
    if len(rows) < 2:
        raise ValueError("관측 행이 두 개 이상 필요합니다.")
    for row in rows:
        for key in row:
            if key == "engine_state":
                continue
            row[key] = float(row[key]) if key == "elapsed_seconds" else int(row[key])
    times = [row["elapsed_seconds"] for row in rows]
    if times[0] < 0 or any(right <= left for left, right in zip(times, times[1:])):
        raise ValueError("관측 시각은 증가해야 합니다.")
    if times[-1] < duration:
        raise ValueError("지정한 실행 시간까지 관측되지 않았습니다.")

    def delta(first, last, key):
        if first[key] < 0 or last[key] < 0:
            return None
        if last[key] < first[key]:
            raise ValueError(f"누적 지표가 감소했습니다: {key}")
        return last[key] - first[key]

    sections = []
    previous = rows[0]
    for start in range(0, duration, window):
        end = min(start + window, duration)
        # 마지막 구간은 요청 마무리와 종료 관측을 포함합니다.
        selected = [row for row in rows if row["elapsed_seconds"] >= start
                    and (row["elapsed_seconds"] < end or end == duration)]
        if not selected:
            raise ValueError(f"관측이 없는 구간입니다: {start}~{end}")
        last = selected[-1]
        sections.append({
            "nominal_start_seconds": start,
            "nominal_end_seconds": end,
            "delta_from_seconds": previous["elapsed_seconds"],
            "last_sample_seconds": last["elapsed_seconds"],
            "samples": len(selected),
            "heap_min_bytes": min(row["heap_used_bytes"] for row in selected),
            "heap_max_bytes": max(row["heap_used_bytes"] for row in selected),
            "heap_end_bytes": last["heap_used_bytes"],
            "gc_count_delta": delta(previous, last, "gc_count"),
            "gc_time_ms_delta": delta(previous, last, "gc_time_ms"),
            "completed_calls_delta": delta(previous, last, "completed_calls"),
            "sampled_queue_max": max(row["queued_commands"] for row in selected),
            "states": sorted({row["engine_state"] for row in selected}),
        })
        previous = last
    return {"source": path.name, "requested_duration_seconds": duration,
            "window_seconds": window, "samples": len(rows),
            "largest_sample_gap_seconds": round(max(b-a for a, b in zip(times, times[1:])), 3),
            "windows": sections}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path)
    parser.add_argument("--duration", type=int, required=True)
    parser.add_argument("--window", type=int, default=120)
    args = parser.parse_args()
    if args.duration <= 0 or args.window <= 0:
        parser.error("duration과 window는 양수여야 합니다.")
    print(json.dumps(summarize(args.csv, args.duration, args.window), ensure_ascii=False, indent=2))
