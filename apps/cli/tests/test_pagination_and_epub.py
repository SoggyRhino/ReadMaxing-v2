import json
import os
from pathlib import Path
import subprocess

import httpx
import pytest

from api.client import EdgeClient
from api.novels import download_novel
from api.stages import list_all_stages
from integrations import epub_cli
from tests.conftest import paginated


def test_download_novel_and_list_all_stages_paginate_across_pages() -> None:
    def handler(req: httpx.Request) -> httpx.Response:
        page = int(req.url.params.get("page", "1"))
        match (req.url.path, page):
            case ("/novels/n1/download", 1):
                return httpx.Response(
                    200,
                    json={
                        "novel": {"id": "n1", "title": "Multi-Page Novel"},
                        "pipeline": None,
                        "stats": {"processed_chapters": 1, "uncached_chapters": 0},
                        **paginated("chapters", [{"chapter_number": 1, "chapter_title": "One", "content": "Hello"}], page=1, limit=1, total=2),
                    },
                )
            case ("/novels/n1/download", 2):
                return httpx.Response(
                    200,
                    json={
                        "novel": {"id": "n1", "title": "Multi-Page Novel"},
                        "pipeline": None,
                        "stats": {"processed_chapters": 1, "uncached_chapters": 0},
                        **paginated("chapters", [{"chapter_number": 2, "chapter_title": "Two", "content": "World"}], page=2, limit=1, total=2),
                    },
                )
            case ("/stages", 1):
                return httpx.Response(200, json=paginated("stages", [{"id": "s1", "type": "REGEX", "name": "R1"}], page=1, limit=1, total=2))
            case ("/stages", 2):
                return httpx.Response(200, json=paginated("stages", [{"id": "s2", "type": "TTS", "name": "T1"}], page=2, limit=1, total=2))
            case _:
                return httpx.Response(404)

    with EdgeClient("https://edge.test", "tok", transport=httpx.MockTransport(handler)) as client:
        pages_seen: list[tuple[int, int, int]] = []
        downloaded = download_novel(
            client,
            "n1",
            page_limit=1,
            on_page=lambda p, total, count: pages_seen.append((p, total, count)),
        )
        assert [c["chapter_number"] for c in downloaded["chapters"]] == [1, 2]
        assert pages_seen == [(1, 2, 1), (2, 2, 2)]

        assert [s["id"] for s in list_all_stages(client)] == ["s1", "s2"]


def test_epub_cli_mtime_check_and_normalization(tmp_path: Path) -> None:
    binary = tmp_path / "epub-cli"
    src_dir = tmp_path / "src"
    src_dir.mkdir()
    src_file = src_dir / "Main.kt"

    assert epub_cli.needs_rebuild(binary, source_paths=(src_dir,)) is True

    src_file.write_text("fun main() {}", encoding="utf-8")
    binary.write_text("bin", encoding="utf-8")
    os.utime(src_file, (1000, 1000))
    os.utime(binary, (2000, 2000))
    assert epub_cli.needs_rebuild(binary, source_paths=(src_dir,)) is False

    os.utime(src_file, (3000, 3000))
    assert epub_cli.needs_rebuild(binary, source_paths=(src_dir,)) is True

    normalized = epub_cli.normalize_chapters(
        [{"chapterNumber": 1, "chapterTitle": "  Intro ", "rawContent": "<p>Hi</p>"}],
    )
    assert normalized == [{"chapter_number": 1, "chapter_title": "Intro", "raw_content": "<p>Hi</p>"}]


def test_novel_create_and_download_with_epub_cli_fixtures(
    invoke_json,
    mock_edge,
    monkeypatch: pytest.MonkeyPatch,
    tmp_path: Path,
) -> None:
    fake_epub = tmp_path / "sample.epub"
    fake_epub.write_bytes(b"PK\x03\x04fake")
    fake_bin = tmp_path / "epub-cli"
    fake_bin.write_text("", encoding="utf-8")

    monkeypatch.setattr(epub_cli, "ensure_epub_cli_built", lambda **kwargs: fake_bin)

    def _fake_subprocess_run(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
        match cmd[1]:
            case "parse":
                out = json.dumps(
                    {
                        "title": "Fixture Book",
                        "authors": ["Alice"],
                        "tags": ["sci-fi"],
                        "hash": "abc123",
                        "chapters": [{"chapter_number": 1, "chapter_title": "Chapter One", "raw_content": "<p>Hello</p>"}],
                    },
                )
                return subprocess.CompletedProcess(cmd, 0, stdout=out, stderr="")
            case "build":
                out_idx = cmd.index("--out") + 1
                Path(cmd[out_idx]).write_bytes(b"EPUB-BYTES")
                return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps({"size_bytes": 10}), stderr="")
            case _:
                return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="unknown")

    monkeypatch.setattr(epub_cli.subprocess, "run", _fake_subprocess_run)

    def handler(req: httpx.Request) -> httpx.Response:
        match (req.method, req.url.path):
            case ("POST", "/novels"):
                body = json.loads(req.content)
                return httpx.Response(201, json={"id": "nov-42", "title": body["title"], "chapter_count": len(body["chapters"])})
            case ("GET", "/novels/nov-42/download"):
                return httpx.Response(
                    200,
                    json={
                        "novel": {"id": "nov-42", "title": "Fixture Book", "author": "Alice", "metadata": {"authors": ["Alice"]}},
                        "pipeline": None,
                        "stats": {"processed_chapters": 1, "uncached_chapters": 0},
                        **paginated("chapters", [{"chapter_number": 1, "chapter_title": "Chapter One", "content": "Plain paragraph"}], limit=100),
                    },
                )
            case _:
                return httpx.Response(404)

    mock_edge(handler)

    assert invoke_json(["--yes", "--json", "novel", "create", str(fake_epub)]) == {
        "id": "nov-42",
        "title": "Fixture Book",
        "chapter_count": 1,
    }

    out_epub = tmp_path / "out.epub"
    assert invoke_json(["--json", "novel", "download", "nov-42", "--out", str(out_epub)])["size_bytes"] == 10
    assert out_epub.read_bytes() == b"EPUB-BYTES"


def test_download_chapter_audio_is_atomic_and_cleans_part_file(tmp_path: Path) -> None:
    from api.client import ApiError
    from api.novels import download_chapter_audio

    class _FailingStream(httpx.SyncByteStream):
        def __iter__(self):
            yield b"partial-"
            raise httpx.ReadError("connection dropped")

    def handler(req: httpx.Request) -> httpx.Response:
        if req.url.params.get("pipeline_id") == "ok":
            return httpx.Response(200, content=b"full-audio-bytes")
        return httpx.Response(200, stream=_FailingStream())

    out_file = tmp_path / "ch1.ogg"
    part_file = tmp_path / ".ch1.ogg.part"

    with EdgeClient("https://edge.test", "tok", transport=httpx.MockTransport(handler)) as client:
        with pytest.raises(ApiError):
            download_chapter_audio(client, "n1", 1, pipeline_id="fail", output_path=out_file)
        assert not out_file.exists()
        assert not part_file.exists()

        written = download_chapter_audio(client, "n1", 1, pipeline_id="ok", output_path=out_file)
        assert written == len(b"full-audio-bytes")
        assert out_file.read_bytes() == b"full-audio-bytes"
        assert not part_file.exists()


def test_download_novel_respects_max_pages_and_empty_page() -> None:
    from api.client import ApiError

    def handler(req: httpx.Request) -> httpx.Response:
        if req.url.path == "/novels/empty/download":
            return httpx.Response(
                200,
                json={"novel": {"id": "empty"}, "chapters": [], "pagination": {"has_next": True, "total_pages": 99}},
            )
        page = int(req.url.params.get("page", "1"))
        return httpx.Response(
            200,
            json={
                "novel": {"id": "inf"},
                "chapters": [{"chapter_number": page, "content": "x"}],
                "pagination": {"has_next": True, "total_pages": 9999},
            },
        )

    with EdgeClient("https://edge.test", "tok", transport=httpx.MockTransport(handler)) as client:
        assert download_novel(client, "empty")["chapters"] == []
        with pytest.raises(ApiError, match="max_pages"):
            download_novel(client, "inf", max_pages=2)


def test_epub_cli_timeouts_raise_runtime_error(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    fake_epub = tmp_path / "book.epub"
    fake_epub.write_bytes(b"PK")
    fake_bin = tmp_path / "epub-cli"
    fake_bin.write_text("", encoding="utf-8")

    monkeypatch.setattr(epub_cli, "ensure_epub_cli_built", lambda **kwargs: fake_bin)
    seen_timeouts: list[object] = []

    def _timeout_run(cmd: list[str], **kwargs: object) -> subprocess.CompletedProcess[str]:
        seen_timeouts.append(kwargs.get("timeout"))
        raise subprocess.TimeoutExpired(cmd=cmd, timeout=float(kwargs.get("timeout") or 0))

    monkeypatch.setattr(epub_cli.subprocess, "run", _timeout_run)

    with pytest.raises(RuntimeError, match="timed out"):
        epub_cli.parse_epub_with_cli(fake_epub)
    with pytest.raises(RuntimeError, match="timed out"):
        epub_cli.build_epub_with_cli({"title": "T", "chapters": []}, tmp_path / "out.epub")

    assert seen_timeouts == [epub_cli.EPUB_CLI_TIMEOUT_S, epub_cli.EPUB_CLI_TIMEOUT_S]
