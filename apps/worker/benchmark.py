import argparse
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
import io
import logging
import os
from pathlib import Path
import sys
import threading
import time
from typing import Any, Sequence
import wave
from stages.models import MODEL_REGISTRY, TTSModel
from stages.models.phonon import DEFAULT_PHONON_MODEL
from stages.models.zonos3 import DEFAULT_ZONOS3_MODEL

PARAGRAPH_100_WORDS = (
    "The lantern flickered against the damp stone corridor as Marcus stepped carefully over the "
    "cracked flagstones. Somewhere far below the ancient library, water dripped in a steady, "
    "patient rhythm that echoed through the dark vaulted halls. He shifted the heavy leather "
    "satchel on his shoulder and paused to listen. Nothing moved in the shadows ahead, yet the "
    "air felt unusually warm, carrying the faint scent of cedar smoke and old parchment. Taking "
    "a slow breath, he adjusted the brass dial on his lamp, watched the golden glow brighten, "
    "and continued down the winding staircase toward the sealed archive chamber below."
)


@dataclass(frozen=True)
class BenchmarkSpec:
    label: str
    engine_id: str
    model_name: str
    config: dict[str, Any]


@dataclass(frozen=True)
class BenchmarkRow:
    label: str
    engine_id: str
    threads: int
    paragraphs: int
    words_per_run: int
    load_s: float = 0.0
    wall_s: float = 0.0
    total_audio_s: float = 0.0
    speed_hr_per_hr: float = 0.0
    throughput_hr_per_hr: float = 0.0
    words_per_s: float = 0.0
    error: str | None = None


def build_source_text(paragraphs: int) -> str:
    if paragraphs < 1:
        raise ValueError("paragraphs must be >= 1")
    return "\n\n".join([PARAGRAPH_100_WORDS] * paragraphs)


def wav_duration_seconds(wav_bytes: bytes) -> float:
    with wave.open(io.BytesIO(wav_bytes), "rb") as wf:
        rate = wf.getframerate()
        if rate <= 0:
            return 0.0
        return wf.getnframes() / float(rate)


def default_benchmark_specs(
    *,
    selected_engines: Sequence[str] | None = None,
    kokoro_model: str = "kokoro-v1.0",
    phonon_model: str = DEFAULT_PHONON_MODEL,
    zonos_model: str = DEFAULT_ZONOS3_MODEL,
    auto_download: bool = True,
) -> list[BenchmarkSpec]:
    phonon_lower = phonon_model.lower()
    if "31m" in phonon_lower:
        phonon_label = "Phonon 31M"
    elif "40m" in phonon_lower:
        phonon_label = "Phonon 40M"
    else:
        phonon_label = f"Phonon ({phonon_model})"

    all_specs = [
        BenchmarkSpec(
            label="Kokoro v1.0",
            engine_id="kokoro",
            model_name=kokoro_model,
            config={"auto_download": auto_download},
        ),
        BenchmarkSpec(
            label=phonon_label,
            engine_id="phonon",
            model_name=phonon_model,
            config={"lang": "en", "quant": "q8_0"},
        ),
        BenchmarkSpec(
            label="ZONOS3-Mini (CPU)",
            engine_id="zonos3",
            model_name=zonos_model,
            config={"device": "cpu"},
        ),
        BenchmarkSpec(
            label="ZONOS3-Mini (GPU)",
            engine_id="zonos3",
            model_name=zonos_model,
            config={"device": "cuda"},
        ),
    ]
    if not selected_engines:
        return all_specs
    wanted = {e.strip().lower() for e in selected_engines if e.strip()}
    return [s for s in all_specs if s.engine_id in wanted]


def run_benchmark_cell(
    spec: BenchmarkSpec,
    *,
    source_text: str,
    paragraphs: int,
    threads: int,
    models_dir: Path | None = None,
    registry: dict[str, type[TTSModel]] | None = None,
) -> BenchmarkRow:
    active_registry = registry if registry is not None else MODEL_REGISTRY
    words_per_run = len(source_text.split())
    model_cls = active_registry.get(spec.engine_id)
    if model_cls is None:
        return BenchmarkRow(
            label=spec.label,
            engine_id=spec.engine_id,
            threads=threads,
            paragraphs=paragraphs,
            words_per_run=words_per_run,
            error=f"Unknown engine '{spec.engine_id}'",
        )

    instances: list[TTSModel] = []
    try:
        t_load_start = time.perf_counter()
        for _ in range(threads):
            inst = model_cls(model_name=spec.model_name, models_dir=models_dir)
            inst.load(spec.config)
            instances.append(inst)
        load_s = time.perf_counter() - t_load_start

        barrier = threading.Barrier(threads)

        def _worker(inst: TTSModel) -> bytes:
            barrier.wait()
            return inst.synthesize(
                source_text,
                sample_rate_hz=None,
                bitrate_kbps=32,
                audio_format="wav",
                config=spec.config,
            )

        t_run_start = time.perf_counter()
        if threads == 1:
            outputs = [
                instances[0].synthesize(
                    source_text,
                    sample_rate_hz=None,
                    bitrate_kbps=32,
                    audio_format="wav",
                    config=spec.config,
                ),
            ]
        else:
            with ThreadPoolExecutor(max_workers=threads) as pool:
                futures = [pool.submit(_worker, inst) for inst in instances]
                outputs = [f.result() for f in futures]
        wall_s = max(time.perf_counter() - t_run_start, 1e-9)

        total_audio_s = sum(wav_duration_seconds(audio) for audio in outputs)
        avg_audio_s = total_audio_s / threads
        speed_hr_per_hr = avg_audio_s / wall_s
        throughput_hr_per_hr = total_audio_s / wall_s
        words_per_s = (words_per_run * threads) / wall_s

        return BenchmarkRow(
            label=spec.label,
            engine_id=spec.engine_id,
            threads=threads,
            paragraphs=paragraphs,
            words_per_run=words_per_run,
            load_s=load_s,
            wall_s=wall_s,
            total_audio_s=total_audio_s,
            speed_hr_per_hr=speed_hr_per_hr,
            throughput_hr_per_hr=throughput_hr_per_hr,
            words_per_s=words_per_s,
        )
    except Exception as exc:
        return BenchmarkRow(
            label=spec.label,
            engine_id=spec.engine_id,
            threads=threads,
            paragraphs=paragraphs,
            words_per_run=words_per_run,
            error=str(exc) or type(exc).__name__,
        )
    finally:
        for inst in instances:
            try:
                inst.unload()
            except Exception:
                pass


def format_throughput_table(rows: Sequence[BenchmarkRow]) -> str:
    headers = (
        "Model",
        "Threads",
        "Text",
        "Audio (s)",
        "Wall (s)",
        "Speed (hr/hr)",
        "Throughput (hr/hr)",
        "Words/s",
        "Status",
    )
    rendered_rows: list[tuple[str, ...]] = []
    for row in rows:
        text_desc = f"{row.paragraphs}p ({row.words_per_run}w)"
        if row.error:
            short_err = " ".join(row.error.split())
            if len(short_err) > 72:
                short_err = short_err[:69].rstrip() + "..."
            rendered_rows.append(
                (
                    row.label,
                    str(row.threads),
                    text_desc,
                    "-",
                    "-",
                    "-",
                    "-",
                    "-",
                    f"ERROR: {short_err}",
                ),
            )
        else:
            rendered_rows.append(
                (
                    row.label,
                    str(row.threads),
                    text_desc,
                    f"{row.total_audio_s:.2f}",
                    f"{row.wall_s:.2f}",
                    f"{row.speed_hr_per_hr:.2f}",
                    f"{row.throughput_hr_per_hr:.2f}",
                    f"{row.words_per_s:.1f}",
                    "OK",
                ),
            )

    widths = [
        max(len(headers[i]), *(len(r[i]) for r in rendered_rows)) if rendered_rows else len(headers[i])
        for i in range(len(headers))
    ]
    sep = "| " + " | ".join("-" * w for w in widths) + " |"
    lines = [
        "| " + " | ".join(headers[i].ljust(widths[i]) for i in range(len(headers))) + " |",
        sep,
    ]
    for r in rendered_rows:
        lines.append("| " + " | ".join(r[i].ljust(widths[i]) for i in range(len(headers))) + " |")
    return "\n".join(lines)


def _parse_thread_counts(raw_threads: str | None, max_threads: int) -> list[int]:
    if raw_threads:
        counts = sorted({int(tok.strip()) for tok in raw_threads.split(",") if tok.strip()})
        if not counts or any(c < 1 for c in counts):
            raise ValueError("--threads values must be positive integers")
        return counts
    if max_threads < 1:
        raise ValueError("--max-threads must be >= 1")
    return list(range(1, max_threads + 1))


def _build_parser() -> argparse.ArgumentParser:
    cpu_count = os.cpu_count() or 1
    parser = argparse.ArgumentParser(
        prog="readmaxing-worker-bench",
        description=(
            "Build a naive multithreaded TTS throughput table (speed & total throughput in hours of audio per hour)."
        ),
    )
    parser.add_argument(
        "-n",
        "--paragraphs",
        "--text-size",
        dest="paragraphs",
        type=int,
        default=1,
        help="Number of 100-word paragraphs per model run (default: 1).",
    )
    parser.add_argument(
        "--max-threads",
        type=int,
        default=cpu_count,
        help=f"Run 1..N models in parallel up to max threads (default: {cpu_count}).",
    )
    parser.add_argument(
        "--threads",
        help="Explicit comma-separated thread counts to test (overrides --max-threads, e.g. '1,2,4').",
    )
    parser.add_argument(
        "--models",
        default="kokoro,phonon,zonos3",
        help="Comma-separated TTS engines to benchmark (default: kokoro,phonon,zonos3).",
    )
    parser.add_argument(
        "--models-dir",
        help="Directory for local model weights (defaults to READMAXING_MODELS_DIR or <repo>/models).",
    )
    parser.add_argument(
        "--kokoro-model",
        default="kokoro-v1.0",
        help="Kokoro model name/file (default: kokoro-v1.0).",
    )
    parser.add_argument(
        "--phonon-model",
        default=DEFAULT_PHONON_MODEL,
        help=f"Phonon model ref (default: {DEFAULT_PHONON_MODEL}).",
    )
    parser.add_argument(
        "--zonos-model",
        default=DEFAULT_ZONOS3_MODEL,
        help=f"ZONOS3-Mini HuggingFace repo/path (default: {DEFAULT_ZONOS3_MODEL}).",
    )
    parser.add_argument(
        "--no-auto-download",
        action="store_true",
        help="Disable automatic download of missing Kokoro weights.",
    )
    parser.add_argument(
        "--log-level",
        default="WARNING",
        choices=("DEBUG", "INFO", "WARNING", "ERROR"),
        help="Logging verbosity (default: WARNING).",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    logging.basicConfig(
        level=getattr(logging, args.log_level),
        format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
    )

    try:
        source_text = build_source_text(args.paragraphs)
        thread_counts = _parse_thread_counts(args.threads, args.max_threads)
    except ValueError as exc:
        print(f"Invalid argument: {exc}", file=sys.stderr)
        return 2

    selected = [m.strip() for m in args.models.split(",") if m.strip()]
    specs = default_benchmark_specs(
        selected_engines=selected,
        kokoro_model=args.kokoro_model,
        phonon_model=args.phonon_model,
        zonos_model=args.zonos_model,
        auto_download=not args.no_auto_download,
    )
    if not specs:
        print(f"No matching models found for --models={args.models}", file=sys.stderr)
        return 2

    models_dir = Path(args.models_dir) if args.models_dir else None
    rows: list[BenchmarkRow] = []

    print(
        f"Benchmarking {len(specs)} model(s) | text={args.paragraphs} paragraph(s) "
        f"({len(source_text.split())} words) | threads={thread_counts}",
        flush=True,
    )

    for spec in specs:
        for t in thread_counts:
            print(f"  Running {spec.label} ({spec.model_name}) x{t} thread(s)...", flush=True)
            row = run_benchmark_cell(
                spec,
                source_text=source_text,
                paragraphs=args.paragraphs,
                threads=t,
                models_dir=models_dir,
            )
            rows.append(row)
            if row.error:
                print(f"    -> FAILED: {row.error}", flush=True)
                # Stop scaling threads for this model once it fails to load/run
                break
            print(
                f"    -> audio={row.total_audio_s:.2f}s wall={row.wall_s:.2f}s "
                f"speed={row.speed_hr_per_hr:.2f} hr/hr "
                f"throughput={row.throughput_hr_per_hr:.2f} hr/hr",
                flush=True,
            )

    print()
    print(format_throughput_table(rows))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
