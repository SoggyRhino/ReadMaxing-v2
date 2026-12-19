import argparse
import logging
import os
from pathlib import Path
import signal
import sys
import threading
from typing import Sequence
from client import WorkerApiError, WorkerClient, WorkerConfigError
from simple_runner import RunOutcome, SimpleRunner
from stages import ModelManager

MIN_VISIBILITY_TIMEOUT_S = 10
MAX_VISIBILITY_TIMEOUT_S = 43_200

def _find_env_local() -> Path | None:
    seen: set[Path] = set()
    for base in (Path.cwd(), Path(__file__).resolve().parent):
        resolved_base = base.resolve()
        for candidate in (resolved_base, *resolved_base.parents):
            if candidate in seen:
                continue
            seen.add(candidate)
            env_path = candidate / ".env.local"
            if env_path.is_file():
                return env_path
    return None


def _read_dotenv_value(path: Path, key: str) -> str:
    if not path.is_file():
        return ""
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        if k.strip() == key:
            return v.strip().strip('"').strip("'")
    return ""


def _resolve_setting(cli_value: str | None, env_key: str) -> str:
    if cli_value and cli_value.strip():
        return cli_value.strip()
    env_val = os.environ.get(env_key, "").strip()
    if env_val:
        return env_val
    env_path = _find_env_local()
    return _read_dotenv_value(env_path, env_key) if env_path is not None else ""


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

    logging.basicConfig(
        level=getattr(logging, args.log_level),
        format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
    )
    logger = logging.getLogger("worker.main")

    worker_url = _resolve_setting(args.worker_url, "WORKER_URL")
    worker_token = _resolve_setting(args.token, "WORKER_TOKEN")

    try:
        client = WorkerClient(worker_url, worker_token)
    except WorkerConfigError as exc:
        logger.error("%s (pass via CLI flags, environment, or .env.local)", exc)
        return 1

    models_dir = Path(args.models_dir) if args.models_dir else None
    model_manager = ModelManager(models_dir=models_dir)

    runner = SimpleRunner(
        client,
        model_manager=model_manager,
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

    # TODO: start dedicated background thread for worker heartbeat / node metrics.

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
    if received_signal:
        logger.info("Worker stopped cleanly after signal %s.", received_signal[0])
    else:
        logger.info("Worker stopped cleanly.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
