from pathlib import Path
import tempfile
import threading
import time
from typing import Any
import unittest

from fakes import DummyTTSModel
from stages.models import ModelManager
from telemetry import HeartbeatReporter, SystemMetricsSampler, WorkerTelemetryState


class FakeHeartbeatClient:
    def __init__(self, *, fail_times: int = 0) -> None:
        self.payloads: list[dict[str, Any]] = []
        self._fail_remaining = fail_times
        self.event = threading.Event()
        self._lock = threading.Lock()

    def heartbeat(self, payload: dict[str, Any], *, timeout: float = 10.0) -> dict[str, Any]:
        with self._lock:
            if self._fail_remaining > 0:
                self._fail_remaining -= 1
                raise RuntimeError("transient network error")
            self.payloads.append(payload)
            self.event.set()
            return {"ok": True}


class TestTelemetry(unittest.TestCase):
    def test_state_transitions_and_job_stage_updates(self) -> None:
        state = WorkerTelemetryState(started_at=1000)
        s, started, job = state.snapshot()
        self.assertEqual(s, "IDLE")
        self.assertEqual(started, 1000)
        self.assertIsNone(job)

        state.start_job(novel_id="n1", pipeline_id="p1", chapter_number=5, started_at=1100)
        state.set_stage("TTS")
        s, _, job = state.snapshot()
        self.assertEqual(s, "PROCESSING")
        self.assertIsNotNone(job)
        assert job is not None
        self.assertEqual(job.novel_id, "n1")
        self.assertEqual(job.chapter_number, 5)
        self.assertEqual(job.stage_type, "TTS")
        self.assertEqual(job.started_at, 1100)

        state.finish_job()
        s, _, job = state.snapshot()
        self.assertEqual(s, "IDLE")
        self.assertIsNone(job)

    def test_system_metrics_sampler_reads_proc_files_and_handles_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            proc_stat = Path(tmp) / "stat"
            proc_mem = Path(tmp) / "meminfo"
            proc_stat.write_text("cpu  100 0 100 800 0 0 0 0 0 0\n", encoding="utf-8")
            proc_mem.write_text(
                "MemTotal:       16384000 kB\nMemFree:         2048000 kB\nMemAvailable:    8192000 kB\n",
                encoding="utf-8",
            )
            sampler = SystemMetricsSampler(proc_stat=proc_stat, proc_meminfo=proc_mem)

            # Second sample after busy delta (total +100, idle +50 => 50.0% CPU)
            proc_stat.write_text("cpu  150 0 100 850 0 0 0 0 0 0\n", encoding="utf-8")
            metrics = sampler.sample()
            self.assertEqual(metrics["cpu_percent"], 50.0)
            self.assertEqual(metrics["memory_total_mb"], 16000)
            self.assertEqual(metrics["memory_used_mb"], 8000)

            # Missing /proc files gracefully yield None
            missing_sampler = SystemMetricsSampler(
                proc_stat=Path(tmp) / "missing_stat",
                proc_meminfo=Path(tmp) / "missing_mem",
            )
            missing_metrics = missing_sampler.sample()
            self.assertIsNone(missing_metrics["cpu_percent"])
            self.assertIsNone(missing_metrics["memory_used_mb"])
            self.assertIsNone(missing_metrics["memory_total_mb"])

    def test_heartbeat_reporter_periodic_notify_error_resilience_and_stopped_signal(self) -> None:
        client = FakeHeartbeatClient(fail_times=1)
        state = WorkerTelemetryState(started_at=1000)
        reporter = HeartbeatReporter(
            client,
            state,
            loaded_models_fn=lambda: ["kokoro:kokoro-v1.0"],
            interval_s=10.0,
        )

        # First call fails silently without crashing
        self.assertFalse(reporter.emit_once())
        self.assertEqual(client.payloads, [])

        reporter.start()
        try:
            self.assertTrue(client.event.wait(timeout=2.0))
            client.event.clear()

            state.start_job(novel_id="n1", pipeline_id="p1", chapter_number=3, stage_type="AI")
            reporter.notify()
            self.assertTrue(client.event.wait(timeout=2.0))
            self.assertEqual(client.payloads[-1]["state"], "PROCESSING")
            self.assertEqual(client.payloads[-1]["current_job"]["stage_type"], "AI")
            self.assertEqual(client.payloads[-1]["loaded_models"], ["kokoro:kokoro-v1.0"])
        finally:
            reporter.stop(send_final=True)

        self.assertEqual(client.payloads[-1]["state"], "STOPPED")
        self.assertIsNone(client.payloads[-1]["current_job"])

    def test_model_manager_loaded_models_reports_loaded_and_unloaded_state(self) -> None:
        manager = ModelManager(registry={"kokoro": DummyTTSModel})
        self.assertEqual(manager.loaded_models(), [])
        manager.acquire("kokoro", "kokoro-v1.0", config={})
        self.assertEqual(manager.loaded_models(), ["kokoro:kokoro-v1.0"])
        manager.unload_all()
        self.assertEqual(manager.loaded_models(), [])


if __name__ == "__main__":
    unittest.main()
