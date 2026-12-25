from __future__ import annotations

from dataclasses import dataclass
import logging
import os
from pathlib import Path
import platform
import socket
import threading
import time
from typing import Any, Callable, Protocol

logger = logging.getLogger(__name__)

WORKER_VERSION = "0.1.0"


class HeartbeatClient(Protocol):
    def heartbeat(self, payload: dict[str, Any], *, timeout: float = 10.0) -> dict[str, Any]: ...


@dataclass(frozen=True)
class ActiveJobSnapshot:
    novel_id: str
    pipeline_id: str
    chapter_number: int
    stage_type: str | None = None
    started_at: int | None = None

    def to_payload(self) -> dict[str, Any]:
        data: dict[str, Any] = {
            "novel_id": self.novel_id,
            "pipeline_id": self.pipeline_id,
            "chapter_number": self.chapter_number,
        }
        if self.stage_type is not None:
            data["stage_type"] = self.stage_type
        if self.started_at is not None:
            data["started_at"] = self.started_at
        return data


class WorkerTelemetryState:
    """Thread-safe container tracking live worker lifecycle state and active job."""

    def __init__(self, *, started_at: int | None = None) -> None:
        self._lock = threading.Lock()
        self._started_at = int(time.time()) if started_at is None else int(started_at)
        self._state: str = "IDLE"
        self._current_job: ActiveJobSnapshot | None = None

    @property
    def started_at(self) -> int:
        return self._started_at

    def set_state(self, state: str) -> None:
        with self._lock:
            self._state = state
            if state != "PROCESSING":
                self._current_job = None

    def start_job(
        self,
        *,
        novel_id: str,
        pipeline_id: str,
        chapter_number: int,
        stage_type: str | None = None,
        started_at: int | None = None,
    ) -> None:
        ts = int(time.time()) if started_at is None else int(started_at)
        with self._lock:
            self._state = "PROCESSING"
            self._current_job = ActiveJobSnapshot(
                novel_id=novel_id,
                pipeline_id=pipeline_id,
                chapter_number=chapter_number,
                stage_type=stage_type,
                started_at=ts,
            )

    def set_stage(self, stage_type: str | None) -> None:
        with self._lock:
            if self._current_job is not None:
                self._current_job = ActiveJobSnapshot(
                    novel_id=self._current_job.novel_id,
                    pipeline_id=self._current_job.pipeline_id,
                    chapter_number=self._current_job.chapter_number,
                    stage_type=stage_type,
                    started_at=self._current_job.started_at,
                )

    def finish_job(self) -> None:
        with self._lock:
            self._current_job = None
            if self._state == "PROCESSING":
                self._state = "IDLE"

    def snapshot(self) -> tuple[str, int, ActiveJobSnapshot | None]:
        with self._lock:
            return self._state, self._started_at, self._current_job


def _read_proc_cpu_times(proc_stat: Path = Path("/proc/stat")) -> tuple[int, int] | None:
    try:
        first_line = proc_stat.read_text(encoding="utf-8").splitlines()[0]
    except (OSError, IndexError):
        return None
    parts = first_line.split()
    if len(parts) < 5 or parts[0] != "cpu":
        return None
    try:
        values = [int(x) for x in parts[1:]]
    except ValueError:
        return None
    idle = values[3] + (values[4] if len(values) > 4 else 0)
    total = sum(values)
    return idle, total


def _read_proc_meminfo(proc_meminfo: Path = Path("/proc/meminfo")) -> tuple[int, int] | None:
    try:
        content = proc_meminfo.read_text(encoding="utf-8")
    except OSError:
        return None
    mem_total_kb: int | None = None
    mem_avail_kb: int | None = None
    for line in content.splitlines():
        if line.startswith("MemTotal:"):
            parts = line.split()
            if len(parts) >= 2:
                try:
                    mem_total_kb = int(parts[1])
                except ValueError:
                    pass
        elif line.startswith("MemAvailable:"):
            parts = line.split()
            if len(parts) >= 2:
                try:
                    mem_avail_kb = int(parts[1])
                except ValueError:
                    pass
        if mem_total_kb is not None and mem_avail_kb is not None:
            break
    if mem_total_kb is None or mem_avail_kb is None:
        return None
    used_kb = max(0, mem_total_kb - mem_avail_kb)
    return used_kb // 1024, mem_total_kb // 1024


class SystemMetricsSampler:
    """Zero-dependency Linux /proc + stdlib host metrics sampler."""

    def __init__(
        self,
        *,
        proc_stat: Path = Path("/proc/stat"),
        proc_meminfo: Path = Path("/proc/meminfo"),
    ) -> None:
        self._proc_stat = proc_stat
        self._proc_meminfo = proc_meminfo
        self._prev_cpu: tuple[int, int] | None = _read_proc_cpu_times(proc_stat)

    def sample(self) -> dict[str, Any]:
        cpu_percent: float | None = None
        current_cpu = _read_proc_cpu_times(self._proc_stat)
        if current_cpu is not None and self._prev_cpu is not None:
            idle_delta = current_cpu[0] - self._prev_cpu[0]
            total_delta = current_cpu[1] - self._prev_cpu[1]
            if total_delta > 0:
                busy = max(0.0, min(1.0, 1.0 - (idle_delta / total_delta)))
                cpu_percent = round(busy * 100.0, 1)
        if current_cpu is not None:
            self._prev_cpu = current_cpu

        mem = _read_proc_meminfo(self._proc_meminfo)
        memory_used_mb = mem[0] if mem is not None else None
        memory_total_mb = mem[1] if mem is not None else None

        return {
            "hostname": socket.gethostname() or None,
            "platform": platform.system() or None,
            "arch": platform.machine() or None,
            "python_version": platform.python_version() or None,
            "worker_version": WORKER_VERSION,
            "cpu_cores": os.cpu_count(),
            "cpu_percent": cpu_percent,
            "memory_used_mb": memory_used_mb,
            "memory_total_mb": memory_total_mb,
        }


def sample_system_metrics(
    *,
    proc_stat: Path = Path("/proc/stat"),
    proc_meminfo: Path = Path("/proc/meminfo"),
) -> dict[str, Any]:
    """One-shot host metrics helper (gracefully returns None for CPU/RAM on non-Linux hosts)."""
    return SystemMetricsSampler(proc_stat=proc_stat, proc_meminfo=proc_meminfo).sample()


class HeartbeatReporter:
    """Background daemon thread periodically posting worker telemetry to /work/heartbeat."""

    def __init__(
        self,
        client: HeartbeatClient,
        telemetry: WorkerTelemetryState,
        *,
        loaded_models_fn: Callable[[], list[str]] | None = None,
        metrics_sampler: SystemMetricsSampler | None = None,
        interval_s: float = 30.0,
    ) -> None:
        self._client = client
        self._telemetry = telemetry
        self._loaded_models_fn = loaded_models_fn or (lambda: [])
        self._metrics_sampler = metrics_sampler or SystemMetricsSampler()
        self._interval_s = max(0.05, float(interval_s))
        self._wake_event = threading.Event()
        self._stop_event = threading.Event()
        self._thread: threading.Thread | None = None

    def build_payload(self, *, state_override: str | None = None) -> dict[str, Any]:
        state, started_at, current_job = self._telemetry.snapshot()
        effective_state = state_override or state
        metrics = self._metrics_sampler.sample()
        payload: dict[str, Any] = {
            "state": effective_state,
            "started_at": started_at,
            "loaded_models": list(self._loaded_models_fn()),
            "current_job": (
                current_job.to_payload()
                if current_job is not None and effective_state == "PROCESSING"
                else None
            ),
            **metrics,
        }
        return payload

    def emit_once(self, *, state_override: str | None = None) -> bool:
        payload = self.build_payload(state_override=state_override)
        try:
            self._client.heartbeat(payload)
            return True
        except Exception as exc:
            logger.warning("Worker heartbeat failed: %s", exc)
            return False

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop_event.clear()
        self._wake_event.clear()
        self._thread = threading.Thread(
            target=self._run_loop,
            name="worker-heartbeat",
            daemon=True,
        )
        self._thread.start()

    def notify(self) -> None:
        self._wake_event.set()

    def stop(self, *, send_final: bool = True, join_timeout_s: float = 5.0) -> None:
        self._stop_event.set()
        self._wake_event.set()
        if self._thread is not None:
            self._thread.join(timeout=join_timeout_s)
            self._thread = None
        if send_final:
            self._telemetry.set_state("STOPPED")
            self.emit_once(state_override="STOPPED")

    def _run_loop(self) -> None:
        while not self._stop_event.is_set():
            self.emit_once()
            self._wake_event.wait(timeout=self._interval_s)
            self._wake_event.clear()
