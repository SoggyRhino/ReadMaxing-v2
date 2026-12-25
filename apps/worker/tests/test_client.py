import json
import unittest

import httpx

from client import PulledMessage, WorkerApiError, WorkerClient, WorkerConfigError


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
        def handler(request: httpx.Request) -> httpx.Response:
            if request.url.path.endswith("/p1"):
                return httpx.Response(404, json={"error": "Novel missing"})
            return httpx.Response(502, text="not json")

        with WorkerClient("https://edge.example/", "tok", transport=httpx.MockTransport(handler)) as client:
            with self.assertRaises(WorkerApiError) as ctx:
                client.get_pipeline("p1")
            self.assertEqual(ctx.exception.status_code, 404)
            self.assertEqual(ctx.exception.message, "Novel missing")

            with self.assertRaises(WorkerApiError) as ctx:
                client.get_pipeline("p2")
            self.assertEqual(ctx.exception.status_code, 502)
            self.assertEqual(ctx.exception.message, "Bad Gateway")

    def test_wraps_network_timeout_http_exception_and_bad_json(self) -> None:
        for exc in (
            httpx.ConnectError("dns failure"),
            httpx.ReadTimeout("timed out"),
            httpx.RemoteProtocolError("closed"),
        ):
            def _raise(request: httpx.Request, err: Exception = exc) -> httpx.Response:
                raise err

            with WorkerClient("https://edge.example", "tok", transport=httpx.MockTransport(_raise)) as client:
                with self.assertRaises(WorkerApiError) as ctx:
                    client.get_pipeline("p1")
                self.assertIsNone(ctx.exception.status_code)

        def _bad_json(_request: httpx.Request) -> httpx.Response:
            return httpx.Response(200, content=b"{bad json")

        with WorkerClient("https://edge.example", "tok", transport=httpx.MockTransport(_bad_json)) as client:
            with self.assertRaises(WorkerApiError) as ctx:
                client.get_pipeline("p1")
            self.assertEqual(ctx.exception.status_code, 200)
            self.assertIn("Invalid JSON", ctx.exception.message)

        def _bad_utf8(_request: httpx.Request) -> httpx.Response:
            return httpx.Response(200, content=b"\xff\xfe")

        with WorkerClient("https://edge.example", "tok", transport=httpx.MockTransport(_bad_utf8)) as client:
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
        seen_urls: list[str] = []

        def handler(request: httpx.Request) -> httpx.Response:
            seen_urls.append(str(request.url))
            return httpx.Response(200, json={})

        with WorkerClient("https://edge.example", "tok", transport=httpx.MockTransport(handler)) as client:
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

    def test_heartbeat_and_timing_payloads(self) -> None:
        seen_bodies: list[tuple[str, dict[str, object]]] = []

        def handler(request: httpx.Request) -> httpx.Response:
            seen_bodies.append((request.url.path, json.loads(request.content.decode("utf-8"))))
            return httpx.Response(200, json={"ok": True})

        with WorkerClient("https://edge.example", "tok", transport=httpx.MockTransport(handler)) as client:
            client.heartbeat({"state": "IDLE", "started_at": 1000})
            client.complete(
                lease_id="l1",
                novel_id="n1",
                pipeline_id="p1",
                chapter_number=1,
                duration_ms=1234,
                stage_timings={"REGEX": 10, "TTS": 1200},
            )
            client.fail(
                lease_id="l2",
                novel_id="n1",
                pipeline_id="p1",
                chapter_number=2,
                error_message="boom",
                duration_ms=456,
            )

        self.assertEqual(seen_bodies[0][0], "/work/heartbeat")
        self.assertEqual(seen_bodies[1][0], "/work/complete")
        self.assertEqual(seen_bodies[1][1]["duration_ms"], 1234)
        self.assertEqual(seen_bodies[1][1]["stage_timings"], {"REGEX": 10, "TTS": 1200})
        self.assertEqual(seen_bodies[2][0], "/work/fail")
        self.assertEqual(seen_bodies[2][1]["duration_ms"], 456)


if __name__ == "__main__":
    unittest.main()
