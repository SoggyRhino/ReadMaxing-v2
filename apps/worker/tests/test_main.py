import signal
import unittest
from unittest import mock
from client import WorkerApiError
import main as worker_main
from simple_runner import RunOutcome


class TestWorkerMain(unittest.TestCase):
    def test_rejects_invalid_cli_bounds(self) -> None:
        for argv in (
            ["--visibility-timeout", "9"],
            ["--visibility-timeout", "43201"],
            ["--poll-interval", "0"],
            ["--poll-interval", "10", "--max-poll-interval", "5"],
        ):
            with self.assertRaises(SystemExit) as ctx:
                worker_main.main(argv)
            self.assertEqual(ctx.exception.code, 2)

    def test_missing_config_returns_1(self) -> None:
        with mock.patch.object(
            worker_main.WorkerClient,
            "from_env",
            side_effect=worker_main.WorkerConfigError("WORKER_URL is not set"),
        ):
            self.assertEqual(worker_main.main(["--once"]), 1)

    def test_once_exit_codes(self) -> None:
        base_argv = ["--worker-url", "https://edge.example", "--token", "tok", "--once"]
        for outcome, expected in (
            (RunOutcome.IDLE, 0),
            (RunOutcome.COMPLETED, 0),
            (RunOutcome.FAILED, 1),
        ):
            with mock.patch.object(worker_main.SimpleRunner, "run_once", return_value=outcome):
                self.assertEqual(worker_main.main(base_argv), expected)

        with mock.patch.object(
            worker_main.SimpleRunner,
            "run_once",
            side_effect=WorkerApiError("u", "Unauthorized", status_code=401),
        ):
            self.assertEqual(worker_main.main(base_argv), 2)

    def test_signal_handler_stops_cleanly_and_force_exits_on_second_sigint(self) -> None:
        registered: dict[int, object] = {}

        def _fake_signal(signum: int, handler: object) -> None:
            registered[signum] = handler

        def _fake_run_forever(stop_event: object) -> None:
            handler = registered[signal.SIGINT]
            assert callable(handler)
            handler(signal.SIGINT, None)
            self.assertTrue(stop_event.is_set())  # type: ignore[attr-defined]

        with mock.patch("main.signal.signal", side_effect=_fake_signal), mock.patch.object(
            worker_main.SimpleRunner,
            "run_forever",
            side_effect=_fake_run_forever,
        ), mock.patch("logging.Logger.info") as info_mock:
            code = worker_main.main(
                ["--worker-url", "https://edge.example", "--token", "tok"],
            )
            self.assertEqual(code, 0)
            self.assertTrue(info_mock.called)

        registered.clear()

        def _double_sigint(stop_event: object) -> None:
            handler = registered[signal.SIGINT]
            assert callable(handler)
            handler(signal.SIGINT, None)
            handler(signal.SIGINT, None)

        with mock.patch("main.signal.signal", side_effect=_fake_signal), mock.patch.object(
            worker_main.SimpleRunner,
            "run_forever",
            side_effect=_double_sigint,
        ):
            code = worker_main.main(
                ["--worker-url", "https://edge.example", "--token", "tok"],
            )
            self.assertEqual(code, 130)
            self.assertIs(registered[signal.SIGINT], signal.SIG_DFL)


if __name__ == "__main__":
    unittest.main()
