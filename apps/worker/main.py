import argparse
import logging
from pathlib import Path
import signal
import threading
from typing import Sequence
from client import WorkerApiError, WorkerClient, WorkerConfigError
from simple_runner import RunOutcome, SimpleRunner
from stages import ModelManager
from telemetry import HeartbeatReporter, WorkerTelemetryState

MIN_VISIBILITY_TIMEOUT_S = 10
MAX_VISIBILITY_TIMEOUT_S = 43_200


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="readmaxing-worker",
        description="ReadMaxing chapter processing worker node.",
    )
    parser.add_argument(
        "--worker-url",
        help="Edge API base URL (defaults to WORKER_URL env / .env.local).",
    )
    parser.add_argument(
        "--token",
        help="Paired WORKER bearer token (defaults to WORKER_TOKEN env / .env.local).",
    )
    parser.add_argument(
        "--poll-interval",
        type=float,
        default=5.0,
        help="Base sleep interval in seconds when the queue is empty (default: 5.0).",
    )
    parser.add_argument(
        "--max-poll-interval",
        type=float,
        default=30.0,
        help="Maximum backoff sleep interval in seconds (default: 30.0).",
    )
    parser.add_argument(
        "--visibility-timeout",
        type=int,
        default=300,
        help="Queue message lease visibility timeout in seconds (default: 300).",
    )
    parser.add_argument(
        "--heartbeat-interval",
        type=float,
        default=30.0,
        help="Worker heartbeat interval in seconds; 0 disables heartbeats (default: 30.0).",
    )
    parser.add_argument(
        "--models-dir",
        help="Directory containing local TTS model weights (defaults to READMAXING_MODELS_DIR or <repo>/models).",
    )
    parser.add_argument(
        "--once",
        action="store_true",
        help="Pull and process at most one chapter, then exit.",
    )
    parser.add_argument(
        "--log-level",
        default="INFO",
        choices=("DEBUG", "INFO", "WARNING", "ERROR"),
        help="Logging verbosity (default: INFO).",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    if not (MIN_VISIBILITY_TIMEOUT_S <= args.visibility_timeout <= MAX_VISIBILITY_TIMEOUT_S):
        parser.error(
            f"--visibility-timeout must be between {MIN_VISIBILITY_TIMEOUT_S} and {MAX_VISIBILITY_TIMEOUT_S} seconds",
        )
    if args.poll_interval <= 0:
        parser.error("--poll-interval must be > 0")
    if args.max_poll_interval < args.poll_interval:
        parser.error("--max-poll-interval must be >= --poll-interval")
    if args.heartbeat_interval < 0:
        parser.error("--heartbeat-interval must be >= 0")

    logging.basicConfig(
        level=getattr(logging, args.log_level),
        format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
    )
    logger = logging.getLogger("worker.main")

    try:
        client = WorkerClient.from_env(
            worker_url=args.worker_url,
            worker_token=args.token,
        )
    except WorkerConfigError as exc:
        logger.error("%s (pass via CLI flags, environment, or .env.local)", exc)
        return 1

    with client:
        models_dir = Path(args.models_dir) if args.models_dir else None
        model_manager = ModelManager(models_dir=models_dir)
        telemetry = WorkerTelemetryState()
        heartbeat_reporter: HeartbeatReporter | None = None
        if not args.once and args.heartbeat_interval > 0:
            heartbeat_reporter = HeartbeatReporter(
                client,
                telemetry,
                loaded_models_fn=model_manager.loaded_models,
                interval_s=args.heartbeat_interval,
            )

        runner = SimpleRunner(
            client,
            model_manager=model_manager,
            telemetry=telemetry,
            heartbeat_reporter=heartbeat_reporter,
            poll_interval_s=args.poll_interval,
            max_poll_interval_s=args.max_poll_interval,
            visibility_timeout_ms=args.visibility_timeout * 1000,
        )

        if args.once:
            try:
                outcome = runner.run_once()
            except WorkerApiError as exc:
                if exc.is_auth_error:
                    logger.error("Fatal authentication error (%s): %s", exc.status_code, exc)
                    return 2
                raise
            finally:
                model_manager.unload_all()
            logger.info("Single run finished (outcome=%s)", outcome.value)
            return 0 if outcome is not RunOutcome.FAILED else 1

        stop_event = threading.Event()
        received_signal: list[int] = []

        def _handle_signal(signum: int, _frame: object) -> None:
            if stop_event.is_set() and signum == signal.SIGINT:
                signal.signal(signal.SIGINT, signal.SIG_DFL)
                raise KeyboardInterrupt
            if not received_signal:
                received_signal.append(signum)
            stop_event.set()

        signal.signal(signal.SIGINT, _handle_signal)
        if hasattr(signal, "SIGTERM"):
            signal.signal(signal.SIGTERM, _handle_signal)

        if heartbeat_reporter is not None:
            heartbeat_reporter.start()

        logger.info("Starting SimpleRunner against %s", client.worker_url)
        try:
            runner.run_forever(stop_event=stop_event)
        except WorkerApiError as exc:
            if exc.is_auth_error:
                return 2
            raise
        except KeyboardInterrupt:
            logger.warning("Forced shutdown requested via second SIGINT.")
            return 130
        finally:
            if heartbeat_reporter is not None:
                heartbeat_reporter.stop(send_final=True)
        if received_signal:
            logger.info("Worker stopped cleanly after signal %s.", received_signal[0])
        else:
            logger.info("Worker stopped cleanly.")
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
