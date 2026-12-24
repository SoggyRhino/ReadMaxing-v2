import json

import httpx
import pytest
from typer.testing import CliRunner

import cli
from api.client import ConfigError
from context import AppContext


@pytest.mark.parametrize(
    "args",
    [
        ["--help"],
        ["auth", "--help"],
        ["novel", "--help"],
        ["stage", "--help"],
        ["stage", "create", "--help"],
        ["pipeline", "--help"],
        ["cursor", "--help"],
        ["ai", "--help"],
        ["work", "--help"],
    ],
)
def test_help_flags_succeed(runner: CliRunner, args: list[str]) -> None:
    result = runner.invoke(cli.app, args)
    assert result.exit_code == 0, result.output
    assert "Usage:" in result.output


def test_confirmation_requires_yes_in_non_tty(mock_edge, capsys: pytest.CaptureFixture[str]) -> None:
    mock_edge(lambda req: httpx.Response(200, json={"deleted": True}))

    # Without --yes in non-TTY, main() exits 1 with helpful ValidationError
    code = cli.main(["--no-input", "novel", "delete", "nov-1"])
    captured = capsys.readouterr()
    assert code == 1
    assert "--yes" in captured.err

    # With --yes, succeeds cleanly
    code = cli.main(["--yes", "--no-input", "--json", "novel", "delete", "nov-1"])
    captured = capsys.readouterr()
    assert code == 0
    assert json.loads(captured.out)["deleted"] is True


def test_api_and_config_errors_emit_json_when_requested(
    mock_edge,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    mock_edge(lambda req: httpx.Response(404, json={"error": "Novel not found"}))
    code = cli.main(["--json", "novel", "chapters", "missing-id"])
    captured = capsys.readouterr()
    assert code == 1
    err_payload = json.loads(captured.err)
    assert "Novel not found" in err_payload["error"]

    def _boom(self: AppContext, **kwargs: object) -> object:
        raise ConfigError("WORKER_URL is not set")

    monkeypatch.setattr(AppContext, "client", _boom)
    code = cli.main(["--json", "auth", "me"])
    captured = capsys.readouterr()
    assert code == 1
    assert "WORKER_URL" in json.loads(captured.err)["error"]


def test_auth_pair_emits_android_deep_link(
    mock_edge,
    capsys: pytest.CaptureFixture[str],
) -> None:
    from commands.auth import build_pairing_deep_link

    assert (
        build_pairing_deep_link("https://readmaxing.example.workers.dev/", "ABCD-EFGH")
        == "readmaxing://pair?url=https%3A%2F%2Freadmaxing.example.workers.dev&code=ABCD-EFGH"
    )

    mock_edge(
        lambda req: httpx.Response(
            201,
            json={
                "code": "ABCD-EFGH",
                "role": "ADMIN",
                "label": "pixel",
                "expires_at": 1800000000,
                "expires_in": 300,
            },
        )
    )

    exit_code = cli.main(["--no-input", "--json", "auth", "pair", "--role", "admin", "--label", "pixel"])
    captured = capsys.readouterr()
    assert exit_code == 0
    payload = json.loads(captured.out)
    assert payload["code"] == "ABCD-EFGH"
    assert payload["deep_link"].startswith("readmaxing://pair?url=")
    assert "code=ABCD-EFGH" in payload["deep_link"]
