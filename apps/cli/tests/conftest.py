from collections.abc import Callable
import json
from typing import Any

import httpx
import pytest
from typer.testing import CliRunner

import cli
from api.client import EdgeClient
from context import AppContext


def paginated(key: str, items: list[dict[str, Any]], *, page: int = 1, limit: int = 20, total: int | None = None) -> dict[str, Any]:
    resolved_total = len(items) if total is None else total
    total_pages = (resolved_total + limit - 1) // limit if resolved_total else 0
    return {
        key: items,
        "pagination": {
            "page": page,
            "limit": limit,
            "total": resolved_total,
            "total_pages": total_pages,
            "has_next": page < total_pages,
            "has_prev": total_pages > 0 and page > 1,
        },
    }


@pytest.fixture()
def runner() -> CliRunner:
    return CliRunner()


@pytest.fixture()
def invoke_json(runner: CliRunner) -> Callable[[list[str]], Any]:
    def _run(args: list[str]) -> Any:
        res = runner.invoke(cli.app, args)
        assert res.exit_code == 0, res.output
        return json.loads(res.output)

    return _run


@pytest.fixture()
def mock_edge(monkeypatch: pytest.MonkeyPatch) -> Callable[[Callable[[httpx.Request], httpx.Response]], list[httpx.Request]]:
    """Patch AppContext.client to return an EdgeClient backed by httpx.MockTransport."""

    def _install(handler: Callable[[httpx.Request], httpx.Response]) -> list[httpx.Request]:
        recorded: list[httpx.Request] = []

        def _wrapped(request: httpx.Request) -> httpx.Response:
            recorded.append(request)
            return handler(request)

        transport = httpx.MockTransport(_wrapped)

        def _fake_client(
            self: AppContext,
            *,
            require_auth: bool = True,
            allow_bootstrap: bool = False,
            url_override: str | None = None,
            token_override: str | None = None,
            url_hint: str = "",
            token_hint: str = "",
        ) -> EdgeClient:
            base = (url_override or self.url or "https://edge.test").rstrip("/")
            tok = (token_override or self.token or "test-token") if require_auth else None
            return EdgeClient(base, tok, transport=transport)

        monkeypatch.setattr(AppContext, "client", _fake_client)
        return recorded

    return _install
