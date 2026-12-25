from collections.abc import Iterator
from datetime import datetime, timedelta, timezone
from email.utils import format_datetime
import json

import httpx
import pytest

from edge_client import EdgeApiError, EdgeClient, quote_segment


def test_quote_segment_and_url_params() -> None:
    assert quote_segment("novel/with spaces?x=1") == "novel%2Fwith%20spaces%3Fx%3D1"
    with EdgeClient("https://edge.example.com/") as client:
        url = client.url(
            f"/novels/{quote_segment('id/1')}/chapters",
            params={"page": 2, "limit": 50, "ignored": None},
        )
        assert url == "https://edge.example.com/novels/id%2F1/chapters?page=2&limit=50"


def test_json_crud_and_auth_header() -> None:
    seen: list[tuple[str, str, str | None, bytes]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append((request.method, str(request.url), request.headers.get("Authorization"), request.content))
        if request.method == "DELETE":
            return httpx.Response(204)
        return httpx.Response(200, json={"ok": True, "method": request.method})

    transport = httpx.MockTransport(handler)
    with EdgeClient("https://edge.example.com", "secret_tok", transport=transport) as client:
        assert client.get("/health") == {"ok": True, "method": "GET"}
        assert client.post("/items", {"name": "a"}) == {"ok": True, "method": "POST"}
        assert client.patch("/items/1", {"name": "b"}) == {"ok": True, "method": "PATCH"}
        assert client.delete("/items/1") == {}

    assert [m for m, _, _, _ in seen] == ["GET", "POST", "PATCH", "DELETE"]
    assert all(auth == "Bearer secret_tok" for _, _, auth, _ in seen)
    assert json.loads(seen[1][3].decode("utf-8")) == {"name": "a"}


def test_binary_upload_and_streaming_download() -> None:
    uploaded: dict[str, object] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        if request.method == "PUT":
            uploaded["content_type"] = request.headers.get("Content-Type")
            uploaded["sha"] = request.headers.get("X-Audio-Sha256")
            uploaded["body"] = request.read()
            return httpx.Response(200, json={"audio_id": "aud_1"})
        if request.method == "GET":
            return httpx.Response(
                200,
                content=b"chunk1-chunk2",
                headers={"Content-Type": "audio/ogg"},
            )
        return httpx.Response(404)

    def chunks() -> Iterator[bytes]:
        yield b"part-a-"
        yield b"part-b"

    transport = httpx.MockTransport(handler)
    with EdgeClient("https://edge.example.com", "tok", transport=transport) as client:
        res = client.put(
            "/novels/n1/chapters/1/audio",
            content=chunks(),
            content_type="audio/ogg",
            headers={"X-Audio-Sha256": "deadbeef"},
        )
        assert res == {"audio_id": "aud_1"}
        assert uploaded == {
            "content_type": "audio/ogg",
            "sha": "deadbeef",
            "body": b"part-a-part-b",
        }

        raw, headers = client.get_bytes("/novels/n1/chapters/1/audio")
        assert raw == b"chunk1-chunk2"
        assert headers["content-type"] == "audio/ogg"

        with client.stream_download("/novels/n1/chapters/1/audio") as resp:
            assert b"".join(resp.iter_bytes()) == b"chunk1-chunk2"


def test_error_classification_and_json_error_extraction() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/unauth":
            return httpx.Response(401, json={"error": "Invalid token"})
        if request.url.path == "/missing":
            return httpx.Response(404, json={"error": "Novel not found"})
        if request.url.path == "/bad-json":
            return httpx.Response(200, text="not-json")
        return httpx.Response(500, text="boom")

    transport = httpx.MockTransport(handler)
    with EdgeClient("https://edge.example.com", "tok", transport=transport) as client:
        with pytest.raises(EdgeApiError) as exc_401:
            client.get("/unauth")
        assert exc_401.value.status_code == 401
        assert exc_401.value.message == "Invalid token"
        assert exc_401.value.is_auth_error
        assert not exc_401.value.is_permanent_client_error

        with pytest.raises(EdgeApiError) as exc_404:
            client.get("/missing")
        assert exc_404.value.status_code == 404
        assert exc_404.value.is_permanent_client_error

        with pytest.raises(EdgeApiError, match="Invalid JSON"):
            client.get("/bad-json")


def test_timeout_and_network_errors_are_wrapped() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/timeout":
            raise httpx.ReadTimeout("timed out reading")
        raise httpx.ConnectError("connection refused")

    transport = httpx.MockTransport(handler)
    with EdgeClient("https://edge.example.com", "tok", transport=transport) as client:
        with pytest.raises(EdgeApiError, match="timed out") as exc_t:
            client.get("/timeout")
        assert exc_t.value.status_code is None

        with pytest.raises(EdgeApiError, match="connection refused"):
            client.get("/down")


def test_429_retry_after_delta_and_http_date_and_exhaustion() -> None:
    sleeps: list[float] = []
    calls = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal calls
        calls += 1
        if request.url.path == "/flaky":
            if calls == 1:
                return httpx.Response(429, headers={"Retry-After": "1.5"}, json={"error": "Slow down"})
            if calls == 2:
                future = datetime.now(timezone.utc) + timedelta(seconds=3)
                return httpx.Response(
                    429,
                    headers={"Retry-After": format_datetime(future, usegmt=True)},
                    json={"error": "Still busy"},
                )
            return httpx.Response(200, json={"ok": True})
        return httpx.Response(429, headers={"Retry-After": "10"}, json={"error": "Rate limited"})

    transport = httpx.MockTransport(handler)
    with EdgeClient(
        "https://edge.example.com",
        "tok",
        max_retries=2,
        max_retry_after=5.0,
        sleep_fn=sleeps.append,
        transport=transport,
    ) as client:
        assert client.get("/flaky") == {"ok": True}
        assert len(sleeps) == 2
        assert sleeps[0] == 1.5
        assert 0.0 <= sleeps[1] <= 5.0

        sleeps.clear()
        with pytest.raises(EdgeApiError) as exc_429:
            client.get("/always-429")
        assert exc_429.value.is_rate_limited
        assert exc_429.value.retry_after == 10.0
        # Capped to max_retry_after=5.0 for the 2 retries
        assert sleeps == [5.0, 5.0]


def test_paginate_iterates_all_pages_and_handles_empty() -> None:
    pages = {
        "1": {
            "items": [{"id": 1}, {"id": 2}],
            "pagination": {"page": 1, "limit": 2, "total": 3, "total_pages": 2, "has_next": True, "has_prev": False},
        },
        "2": {
            "items": [{"id": 3}],
            "pagination": {"page": 2, "limit": 2, "total": 3, "total_pages": 2, "has_next": False, "has_prev": True},
        },
    }

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/empty":
            return httpx.Response(
                200,
                json={
                    "items": [],
                    "pagination": {"page": 1, "limit": 20, "total": 0, "total_pages": 0, "has_next": False, "has_prev": False},
                },
            )
        page = request.url.params.get("page", "1")
        return httpx.Response(200, json=pages[page])

    transport = httpx.MockTransport(handler)
    with EdgeClient("https://edge.example.com", "tok", transport=transport) as client:
        all_items = list(client.paginate("/novels", limit=2))
        assert all_items == [{"id": 1}, {"id": 2}, {"id": 3}]

        empty_items = list(client.paginate("/empty"))
        assert empty_items == []


def test_base_url_scheme_and_insecure_http_validation() -> None:
    from edge_client import EdgeConfigError

    for bad_url in ("file:///etc/passwd", "ftp://edge.example.com", "edge.example.com"):
        with pytest.raises(EdgeConfigError):
            EdgeClient(bad_url)

    with pytest.raises(EdgeConfigError, match="insecure http://"):
        EdgeClient("http://edge.example.com", "tok")

    with EdgeClient("http://localhost:8787", "tok") as client:
        assert client.base_url == "http://localhost:8787"
    with EdgeClient("http://127.0.0.1:8787", "tok") as client:
        assert client.base_url == "http://127.0.0.1:8787"
    with EdgeClient("http://edge.example.com", "tok", allow_insecure_http=True) as client:
        assert client.base_url == "http://edge.example.com"


def test_redirects_not_followed_by_default() -> None:
    seen_hosts: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen_hosts.append(request.url.host)
        if request.url.path == "/redir":
            return httpx.Response(302, headers={"Location": "https://evil.example.com/steal"})
        return httpx.Response(200, json={"ok": True})

    with EdgeClient("https://edge.example.com", "secret", transport=httpx.MockTransport(handler)) as client:
        status, _ = client.request("GET", "/redir")
        assert status == 302
    assert seen_hosts == ["edge.example.com"]


def test_paginate_stops_on_empty_page_and_enforces_max_pages() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/empty-next":
            return httpx.Response(
                200,
                json={"items": [], "pagination": {"has_next": True}},
            )
        return httpx.Response(
            200,
            json={"items": [{"id": request.url.params.get("page")}], "pagination": {"has_next": True}},
        )

    with EdgeClient("https://edge.example.com", "tok", transport=httpx.MockTransport(handler)) as client:
        assert list(client.paginate("/empty-next")) == []
        with pytest.raises(EdgeApiError, match="max_pages"):
            list(client.paginate("/infinite", max_pages=3))


def test_429_fallback_backoff_is_jittered_within_bounds() -> None:
    sleeps: list[float] = []

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(429, json={"error": "Rate limited"})

    with EdgeClient(
        "https://edge.example.com",
        "tok",
        max_retries=2,
        sleep_fn=sleeps.append,
        transport=httpx.MockTransport(handler),
    ) as client:
        with pytest.raises(EdgeApiError):
            client.get("/no-retry-after")
    assert len(sleeps) == 2
    assert 0.5 <= sleeps[0] <= 1.0
    assert 1.0 <= sleeps[1] <= 2.0
