from pathlib import Path
import pytest

from edge_client import EdgeClient, EdgeConfigError, find_env_file, get_env_value, set_env_value


def test_find_env_file_walks_up_parents(tmp_path: Path) -> None:
    env_file = tmp_path / ".env.local"
    env_file.write_text("WORKER_URL=https://edge.example.com\n", encoding="utf-8")
    nested = tmp_path / "a" / "b" / "c"
    nested.mkdir(parents=True)

    assert find_env_file(start_dir=nested) == env_file


def test_get_env_value_prefers_os_environ(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    env_file = tmp_path / ".env.local"
    env_file.write_text("WORKER_URL=https://from-file.example.com\n", encoding="utf-8")
    monkeypatch.setenv("WORKER_URL", "https://from-env.example.com")

    assert get_env_value("WORKER_URL", env_file=env_file) == "https://from-env.example.com"


def test_get_env_value_reads_dotenv_and_strips_quotes(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.delenv("ADMIN_TOKEN", raising=False)
    env_file = tmp_path / ".env.local"
    env_file.write_text('ADMIN_TOKEN="tok_12345"\n', encoding="utf-8")

    assert get_env_value("ADMIN_TOKEN", env_file=env_file) == "tok_12345"


def test_set_env_value_creates_and_updates(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("WORKER_TOKEN", raising=False)
    env_file = tmp_path / ".env.local"

    written = set_env_value("WORKER_TOKEN", "rm_tok_1", env_file=env_file)
    assert written == env_file
    assert get_env_value("WORKER_TOKEN", env_file=env_file) == "rm_tok_1"

    set_env_value("WORKER_TOKEN", "rm_tok_2", env_file=env_file)
    assert get_env_value("WORKER_TOKEN", env_file=env_file) == "rm_tok_2"

    import os
    import stat

    if os.name != "nt":
        mode = stat.S_IMODE(env_file.stat().st_mode)
        assert mode == 0o600


def test_from_env_resolves_fallback_token_keys(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.delenv("WORKER_URL", raising=False)
    monkeypatch.delenv("ADMIN_TOKEN", raising=False)
    monkeypatch.delenv("BOOTSTRAP_SECRET", raising=False)

    env_file = tmp_path / ".env.local"
    env_file.write_text(
        "WORKER_URL=https://edge.example.com/\nBOOTSTRAP_SECRET=boot_secret\n",
        encoding="utf-8",
    )

    with EdgeClient.from_env(
        token_env_keys=("ADMIN_TOKEN", "BOOTSTRAP_SECRET"),
        env_file=env_file,
    ) as client:
        assert client.base_url == "https://edge.example.com"
        assert client.token == "boot_secret"


def test_from_env_raises_when_missing_url_or_token(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.delenv("WORKER_URL", raising=False)
    monkeypatch.delenv("ADMIN_TOKEN", raising=False)
    empty_file = tmp_path / ".env.local"
    empty_file.write_text("", encoding="utf-8")

    with pytest.raises(EdgeConfigError, match="WORKER_URL"):
        EdgeClient.from_env(env_file=empty_file)

    empty_file.write_text("WORKER_URL=https://edge.example.com\n", encoding="utf-8")
    with pytest.raises(EdgeConfigError, match="ADMIN_TOKEN"):
        EdgeClient.from_env(env_file=empty_file)
