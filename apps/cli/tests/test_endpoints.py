import json
from pathlib import Path

import httpx
from typer.testing import CliRunner

import cli
from tests.conftest import paginated


def test_auth_endpoints(runner: CliRunner, invoke_json, mock_edge) -> None:
    def handler(req: httpx.Request) -> httpx.Response:
        match (req.method, req.url.path):
            case ("GET", "/health"):
                return httpx.Response(200, json={"ok": True, "service": "api"})
            case ("GET", "/auth/me"):
                return httpx.Response(200, json={"id": "tok-1", "name": "dev-laptop", "role": "ADMIN", "is_bootstrap": False})
            case ("GET", "/auth/tokens"):
                return httpx.Response(
                    200,
                    json=paginated(
                        "tokens",
                        [{"id": "tok-1", "name": "dev-laptop", "role": "ADMIN", "created_at": 1700000000, "last_used_at": None, "revoked_at": None}],
                    ),
                )
            case ("POST", "/auth/revoke"):
                body = json.loads(req.content)
                return httpx.Response(200, json={"id": body["id"], "name": "old", "role": "WORKER", "revoked": True, "already_revoked": False})
            case ("POST", "/auth/pair"):
                return httpx.Response(201, json={"code": "ABCD-EFGH", "role": "WORKER", "expires_at": 1700000300})
            case ("POST", "/auth/redeem"):
                return httpx.Response(201, json={"id": "tok-2", "name": "vm-1", "role": "WORKER", "token": "rm_tok_xyz"})
            case _:
                return httpx.Response(404)

    mock_edge(handler)

    assert invoke_json(["--json", "auth", "health"])["data"]["ok"] is True
    assert invoke_json(["--json", "auth", "me"])["name"] == "dev-laptop"
    assert len(invoke_json(["--json", "auth", "tokens"])["tokens"]) == 1
    assert invoke_json(["--yes", "--json", "auth", "revoke", "tok-9"])["revoked"] is True

    res = runner.invoke(cli.app, ["--no-input", "auth", "pair", "--role", "worker", "--short"])
    assert res.exit_code == 0 and res.output.strip() == "ABCD-EFGH"

    res = runner.invoke(cli.app, ["auth", "redeem", "--name", "vm-1", "--code", "ABCD-EFGH", "--short", "--no-save"])
    assert res.exit_code == 0 and res.output.strip() == "rm_tok_xyz"


def test_ai_endpoints(invoke_json, mock_edge) -> None:
    def handler(req: httpx.Request) -> httpx.Response:
        match (req.method, req.url.path):
            case ("GET", "/ai/providers"):
                include_disabled = req.url.params.get("include_disabled") == "true"
                providers = [
                    {
                        "id": "gemini",
                        "display_name": "Google Gemini",
                        "enabled": True,
                        "models": [{"id": "gemini-2.5-flash", "display_name": "Gemini 2.5 Flash"}],
                    },
                ]
                if include_disabled:
                    providers.append(
                        {
                            "id": "openrouter",
                            "display_name": "OpenRouter",
                            "enabled": False,
                            "models": [{"id": "openai/gpt-4.1-mini", "display_name": "GPT-4.1 Mini"}],
                        },
                    )
                return httpx.Response(200, json={"providers": providers})
            case ("PATCH", "/ai/providers/openrouter"):
                body = json.loads(req.content)
                return httpx.Response(
                    200,
                    json={
                        "id": "openrouter",
                        "display_name": "OpenRouter",
                        "enabled": bool(body.get("enabled")),
                        "models": [],
                    },
                )
            case ("POST", "/ai/providers/openrouter/models"):
                body = json.loads(req.content)
                return httpx.Response(
                    201,
                    json={
                        "provider_id": "openrouter",
                        "id": body["model_id"],
                        "display_name": body.get("display_name"),
                    },
                )
            case ("DELETE", "/ai/providers/openrouter/models"):
                return httpx.Response(
                    200,
                    json={
                        "deleted": True,
                        "provider_id": "openrouter",
                        "model_id": req.url.params.get("model_id"),
                    },
                )
            case ("POST", "/ai/generate"):
                return httpx.Response(200, json={"provider": "gemini", "model": "gemini-2.5-flash", "text": "Hello!"})
            case ("POST", "/ai/run"):
                return httpx.Response(200, json={"provider": "gemini", "model": "gemini-2.5-flash", "text": "Cleaned", "cached": True})
            case ("DELETE", "/ai/cache"):
                return httpx.Response(200, json={"deleted": 4, "novel_id": req.url.params.get("novel_id"), "ai_stage_id": None})
            case _:
                return httpx.Response(404)

    mock_edge(handler)

    assert len(invoke_json(["--json", "ai", "providers", "list"])["providers"]) == 1
    assert len(invoke_json(["--json", "ai", "providers", "list", "--all"])["providers"]) == 2
    assert invoke_json(["--json", "ai", "providers", "enable", "openrouter"])["enabled"] is True
    assert invoke_json(["--yes", "--json", "ai", "providers", "disable", "openrouter"])["enabled"] is False
    added = invoke_json(["--json", "ai", "providers", "add-model", "openrouter", "meta-llama/llama-4-scout", "--name", "Llama 4"])
    assert added["id"] == "meta-llama/llama-4-scout"
    removed = invoke_json(["--yes", "--json", "ai", "providers", "remove-model", "openrouter", "meta-llama/llama-4-scout"])
    assert removed["deleted"] is True and removed["model_id"] == "meta-llama/llama-4-scout"

    assert invoke_json(["--json", "ai", "generate", "--provider", "gemini", "--model", "gemini-2.5-flash", "--prompt", "Hi"])["text"] == "Hello!"
    assert invoke_json(["--json", "ai", "run", "--stage", "st-1", "--novel", "nov-1", "--text", "raw"])["cached"] is True
    assert invoke_json(["--yes", "--json", "ai", "cache-clear", "--novel", "nov-1"])["deleted"] == 4


def test_novel_stage_cursor_and_work_endpoints(invoke_json, mock_edge, tmp_path: Path) -> None:
    def handler(req: httpx.Request) -> httpx.Response:
        match (req.method, req.url.path):
            case ("GET", "/novels/nov-1/chapters"):
                return httpx.Response(200, json=paginated("chapters", [{"chapter_number": 1, "chapter_title": "Ch 1", "created_at": 1700000000}]))
            case ("GET", "/novels/nov-1/audio"):
                return httpx.Response(200, json=paginated("audio", [{"chapter_number": 1, "pipeline_id": "p-1", "audio_format": "opus", "sample_rate_hz": 24000, "bitrate_kbps": 32, "size_bytes": 1024, "expires_at": 1700000000}]))
            case ("GET", "/novels/nov-1/chapters/1/audio"):
                return httpx.Response(200, content=b"OggS-fake-audio-bytes", headers={"Content-Type": "audio/ogg"})
            case ("GET", "/stages/regex"):
                return httpx.Response(200, json=paginated("stages", [{"id": "s-1", "type": "REGEX", "name": "Strip", "rules": []}]))
            case ("GET", "/cursors"):
                return httpx.Response(200, json={"cursors": [{"id": "c-1", "status": "ACTIVE", "novel_title": "Book", "pipeline_name": "Pipe", "seek_chapter": 1, "priority": 0}], "max_cursors": 10, "in_flight": 0})
            case ("PATCH", "/cursors/c-1"):
                return httpx.Response(200, json={"cursor": {"id": "c-1", "novel_title": "Book", "seek_chapter": 5, "status": "ACTIVE"}, "feed": None})
            case ("POST", "/cursors/trigger"):
                return httpx.Response(200, json={"feed": {"dispatched": [], "in_flight": 0, "window_size": 5}})
            case ("GET", "/work/failures"):
                return httpx.Response(200, json=paginated("failures", [{"id": "f-1", "novel_id": "nov-1", "pipeline_id": "p-1", "chapter_number": 2, "failed_stage_type": "TTS", "failed_step_order": 2, "attempt_count": 3, "error_message": "boom"}]))
            case ("DELETE", "/work/failures/f-1"):
                return httpx.Response(200, json={"deleted": True, "id": "f-1", "feed": None})
            case _:
                return httpx.Response(404)

    mock_edge(handler)

    assert invoke_json(["--json", "novel", "chapters", "nov-1"])["chapters"][0]["chapter_number"] == 1
    assert invoke_json(["--json", "novel", "audio", "nov-1"])["audio"][0]["audio_format"] == "opus"

    audio_out = tmp_path / "ch1.opus"
    assert invoke_json(["--json", "novel", "audio", "nov-1", "--chapter", "1", "--pipeline", "p-1", "--out", str(audio_out)])["size_bytes"] == 21
    assert audio_out.read_bytes() == b"OggS-fake-audio-bytes"

    assert invoke_json(["--json", "stage", "list", "--type", "regex"])["stages"][0]["type"] == "REGEX"
    assert invoke_json(["--json", "cursor", "list"])["cursors"][0]["id"] == "c-1"
    assert invoke_json(["--yes", "--json", "cursor", "seek", "c-1", "--chapter", "5", "--activate"])["cursor"]["seek_chapter"] == 5
    assert invoke_json(["--json", "cursor", "trigger"])["feed"]["window_size"] == 5
    assert invoke_json(["--json", "work", "failures"])["failures"][0]["id"] == "f-1"
    assert invoke_json(["--yes", "--json", "work", "retry", "--id", "f-1"])["deleted"] is True
