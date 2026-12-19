import http.client
import io
import json
from typing import Any
import unittest
from unittest import mock
import urllib.error
from client import PulledMessage, WorkerApiError, WorkerClient, WorkerConfigError


class _FakeResponse:
    def __init__(self, body: bytes, status: int = 200) -> None:
        self._body = body
        self.status = status

    def read(self) -> bytes:
        return self._body

    def __enter__(self) -> "_FakeResponse":
        return self

    def __exit__(self, *args: object) -> bool:
        return False


class TestWorkerClient(unittest.TestCase):
    def test_requires_url_and_token(self) -> None:
        with self.assertRaises(WorkerConfigError):
            WorkerClient("   ", "tok")
        with self.assertRaises(WorkerConfigError):
            WorkerClient("https://edge.example", "  ")

    def test_error_status_classification(self) -> None:
        for code in (401, 403):
            err = WorkerApiError("u", "m", status_code=code)
            self.assertTrue(err.is_auth_error)
            self.assertFalse(err.is_permanent_client_error)
        for code in (400, 404, 413):
            err = WorkerApiError("u", "m", status_code=code)
            self.assertFalse(err.is_auth_error)
            self.assertTrue(err.is_permanent_client_error)
        for code in (429, 500, 502):
            err = WorkerApiError("u", "m", status_code=code)
            self.assertFalse(err.is_auth_error)
            self.assertFalse(err.is_permanent_client_error)

    def test_http_error_extracts_json_detail_or_falls_back(self) -> None:
        client = WorkerClient("https://edge.example/", "tok")
        json_err = urllib.error.HTTPError(
            "https://edge.example/x",
            404,
            "Not Found",
            hdrs={},  # type: ignore[arg-type]
            fp=io.BytesIO(json.dumps({"error": "Novel missing"}).encode("utf-8")),
        )
        with mock.patch("urllib.request.urlopen", side_effect=json_err):
            with self.assertRaises(WorkerApiError) as ctx:
                client.get_pipeline("p1")
        self.assertEqual(ctx.exception.status_code, 404)
        self.assertEqual(ctx.exception.message, "Novel missing")

        plain_err = urllib.error.HTTPError(
            "https://edge.example/x",
            502,
            "Bad Gateway",
            hdrs={},  # type: ignore[arg-type]
            fp=io.BytesIO(b"not json"),
        )
        with mock.patch("urllib.request.urlopen", side_effect=plain_err):
            with self.assertRaises(WorkerApiError) as ctx:
                client.get_pipeline("p1")
        self.assertEqual(ctx.exception.status_code, 502)
        self.assertEqual(ctx.exception.message, "Bad Gateway")

    def test_wraps_network_timeout_http_exception_and_bad_json(self) -> None:
        client = WorkerClient("https://edge.example", "tok")
        for exc in (
            urllib.error.URLError("dns failure"),
            TimeoutError("timed out"),
            http.client.RemoteDisconnected("closed"),
        ):
            with mock.patch("urllib.request.urlopen", side_effect=exc):
                with self.assertRaises(WorkerApiError) as ctx:
                    client.get_pipeline("p1")
            self.assertIsNone(ctx.exception.status_code)

        with mock.patch(
            "urllib.request.urlopen",
            return_value=_FakeResponse(b"{bad json", status=200),
        ):
            with self.assertRaises(WorkerApiError) as ctx:
                client.get_pipeline("p1")
        self.assertEqual(ctx.exception.status_code, 200)
        self.assertIn("Invalid JSON", ctx.exception.message)

        with mock.patch(
            "urllib.request.urlopen",
            return_value=_FakeResponse(b"\xff\xfe", status=200),
        ):
            with self.assertRaises(WorkerApiError) as ctx:
                client.get_pipeline("p1")
        self.assertEqual(ctx.exception.status_code, 200)

    def test_pulled_message_from_api_parsing(self) -> None:
        msg = PulledMessage.from_api(
            {
                "id": "m1",
                "lease_id": "lease-1",
                "attempts": 2,
                "timestamp_ms": 123,
                "body": json.dumps(
                    {
                        "novel_id": "n1",
                        "pipeline_id": "p1",
                        "chapter_number": 4,
                    },
                ),
            },
        )
        self.assertEqual(msg.novel_id, "n1")
        self.assertEqual(msg.chapter_number, 4)

        with self.assertRaises(ValueError):
            PulledMessage.from_api({"lease_id": "l", "body": "{invalid"})
        with self.assertRaises(ValueError):
            PulledMessage.from_api({"lease_id": "l", "body": ["not-a-dict"]})

    def test_url_encodes_identifiers(self) -> None:
        client = WorkerClient("https://edge.example", "tok")
        seen_urls: list[str] = []

        def _fake_open(req: Any, timeout: float = 0) -> _FakeResponse:
            seen_urls.append(req.full_url)
            return _FakeResponse(b"{}")

        with mock.patch("urllib.request.urlopen", side_effect=_fake_open):
            client.get_pipeline("pipe/a b")
            client.get_chapter("novel/1", 3)
            client.upload_chapter_audio(
                novel_id="novel/1",
                chapter_number=3,
                pipeline_id="pipe/1",
                tts_stage_id="tts-1",
                audio_bytes=b"abc",
                content_type="audio/ogg",
                sha256_hex="0" * 64,
            )

        self.assertIn("/pipelines/pipe%2Fa%20b", seen_urls[0])
        self.assertIn("/novels/novel%2F1/chapters/3", seen_urls[1])
        self.assertIn("/novels/novel%2F1/chapters/3/audio?", seen_urls[2])


if __name__ == "__main__":
    unittest.main()
