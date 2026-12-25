import json
import os
from pathlib import Path
import re
import subprocess
from typing import Any, Callable

from api.client import ValidationError
from api.env import REPO_ROOT

_HTML_TAG_REGEX = re.compile(
    r"<\s*(?:!doctype|html|body|p|div|h[1-6]|br|hr|ul|ol|li|blockquote|pre|table|section|article|img)\b",
    re.IGNORECASE,
)

_EPUB_SOURCE_PATHS: tuple[Path, ...] = (
    REPO_ROOT / "tools" / "epub-cli" / "src",
    REPO_ROOT / "tools" / "epub-cli" / "build.gradle.kts",
    REPO_ROOT / "packages" / "epub" / "src",
    REPO_ROOT / "packages" / "epub" / "build.gradle.kts",
)

GRADLE_BUILD_TIMEOUT_S = 300.0
EPUB_CLI_TIMEOUT_S = 120.0


def epub_cli_binary() -> Path:
    bin_name = "epub-cli.bat" if os.name == "nt" else "epub-cli"
    return (
        REPO_ROOT
        / "tools"
        / "epub-cli"
        / "build"
        / "install"
        / "epub-cli"
        / "bin"
        / bin_name
    )


def _gradle_wrapper() -> Path:
    return REPO_ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")


def _latest_source_mtime(paths: tuple[Path, ...] = _EPUB_SOURCE_PATHS) -> float:
    latest = 0.0
    for target in paths:
        if target.is_file():
            latest = max(latest, target.stat().st_mtime)
        elif target.is_dir():
            for child in target.rglob("*"):
                if child.is_file():
                    latest = max(latest, child.stat().st_mtime)
    return latest


def needs_rebuild(binary: Path, *, source_paths: tuple[Path, ...] = _EPUB_SOURCE_PATHS) -> bool:
    if not binary.is_file():
        return True
    binary_mtime = binary.stat().st_mtime
    return _latest_source_mtime(source_paths) > binary_mtime


def ensure_epub_cli_built(
    *,
    force_rebuild: bool = False,
    on_build_start: Callable[[], None] | None = None,
) -> Path:
    binary = epub_cli_binary()
    if not force_rebuild and not needs_rebuild(binary):
        return binary

    gradlew = _gradle_wrapper()
    if not gradlew.is_file():
        raise RuntimeError(f"Gradle wrapper not found at {gradlew}")

    if on_build_start is not None:
        on_build_start()

    try:
        proc = subprocess.run(
            [str(gradlew), ":tools:epub-cli:installDist"],
            cwd=str(REPO_ROOT),
            check=False,
            timeout=GRADLE_BUILD_TIMEOUT_S,
        )
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError(
            f"Gradle build for :tools:epub-cli timed out after {GRADLE_BUILD_TIMEOUT_S:.0f}s",
        ) from exc
    if proc.returncode != 0 or not binary.is_file():
        raise RuntimeError("Failed to build :tools:epub-cli via Gradle")
    return binary


def _extract_epub_cli_error(proc: subprocess.CompletedProcess[str]) -> str:
    detail = proc.stderr.strip() or proc.stdout.strip() or f"exit code {proc.returncode}"
    try:
        err_json = json.loads(detail)
        if isinstance(err_json, dict) and err_json.get("error"):
            return str(err_json["error"])
    except Exception:
        pass
    return detail


def normalize_chapters(chapters: Any) -> list[dict[str, Any]]:
    if not isinstance(chapters, list):
        return []
    normalized: list[dict[str, Any]] = []
    for idx, ch in enumerate(chapters, start=1):
        if not isinstance(ch, dict):
            continue
        ch_num = ch.get("chapter_number")
        if ch_num is None:
            ch_num = ch.get("chapterNumber", idx)
        ch_title = ch.get("chapter_title")
        if ch_title is None:
            ch_title = ch.get("chapterTitle")
        raw_content = ch.get("raw_content")
        if raw_content is None:
            raw_content = ch.get("rawContent", "")
        title_str = str(ch_title).strip() if ch_title is not None else ""
        normalized.append(
            {
                "chapter_number": int(ch_num),
                "chapter_title": title_str or None,
                "raw_content": str(raw_content),
            },
        )
    return normalized


def parse_epub_with_cli(
    epub_path: Path,
    *,
    simplify_html: bool = False,
    on_build_start: Callable[[], None] | None = None,
) -> dict[str, Any]:
    resolved_path = epub_path.expanduser().resolve()
    if not resolved_path.is_file():
        raise ValidationError(f"EPUB file not found: {resolved_path}")

    binary = ensure_epub_cli_built(on_build_start=on_build_start)
    cmd = [str(binary), "parse", str(resolved_path)]
    if simplify_html:
        cmd.append("--simplify-html")

    try:
        proc = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
            timeout=EPUB_CLI_TIMEOUT_S,
        )
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError(
            f"epub-cli parse timed out after {EPUB_CLI_TIMEOUT_S:.0f}s",
        ) from exc
    if proc.returncode != 0:
        raise RuntimeError(f"epub-cli failed: {_extract_epub_cli_error(proc)}")

    try:
        parsed = json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"epub-cli returned invalid JSON: {exc}") from exc

    if not isinstance(parsed, dict):
        raise RuntimeError("epub-cli returned unexpected JSON payload")

    parsed["chapters"] = normalize_chapters(parsed.get("chapters"))
    return parsed


def build_epub_with_cli(
    payload: dict[str, Any],
    output_path: Path,
    *,
    on_build_start: Callable[[], None] | None = None,
) -> dict[str, Any]:
    resolved_output = output_path.expanduser().resolve()
    binary = ensure_epub_cli_built(on_build_start=on_build_start)
    serialized = json.dumps(payload, ensure_ascii=False)

    try:
        proc = subprocess.run(
            [str(binary), "build", "--out", str(resolved_output)],
            input=serialized,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
            timeout=EPUB_CLI_TIMEOUT_S,
        )
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError(
            f"epub-cli build timed out after {EPUB_CLI_TIMEOUT_S:.0f}s",
        ) from exc
    if proc.returncode != 0:
        raise RuntimeError(f"epub-cli build failed: {_extract_epub_cli_error(proc)}")

    try:
        result = json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"epub-cli build returned invalid JSON: {exc}") from exc

    if not isinstance(result, dict):
        raise RuntimeError("epub-cli build returned unexpected JSON payload")
    return result


def _looks_like_html(content: str) -> bool:
    return bool(_HTML_TAG_REGEX.search(content))


def build_epub_payload_from_download(
    downloaded: dict[str, Any],
    *,
    plain_text: bool | None = None,
) -> dict[str, Any]:
    novel = downloaded.get("novel") if isinstance(downloaded.get("novel"), dict) else {}
    metadata = novel.get("metadata") if isinstance(novel.get("metadata"), dict) else {}

    title = str(novel.get("title") or "").strip()
    if not title:
        raise ValidationError("Downloaded novel has an empty title.")

    raw_authors = metadata.get("authors")
    if isinstance(raw_authors, list):
        authors = [str(a).strip() for a in raw_authors if str(a).strip()]
    else:
        author_str = str(novel.get("author") or "").strip()
        authors = [a.strip() for a in author_str.split(",") if a.strip()] if author_str else []

    raw_tags = metadata.get("tags")
    tags = (
        [str(t).strip() for t in raw_tags if str(t).strip()]
        if isinstance(raw_tags, list)
        else []
    )

    chapters_in = downloaded.get("chapters") or []
    if not chapters_in:
        raise ValidationError("Downloaded novel contains no chapters in the requested range.")

    chapters_out: list[dict[str, Any]] = []
    for idx, ch in enumerate(chapters_in, start=1):
        ch_num = ch.get("chapter_number", idx)
        raw_title = str(ch.get("chapter_title") or "").strip()
        ch_title = raw_title or f"Chapter {ch_num}"
        content = str(ch.get("content") or "")
        is_plain = plain_text if plain_text is not None else (not _looks_like_html(content))
        chapters_out.append(
            {
                "chapter_title": ch_title,
                "content": content,
                "plain_text": is_plain,
            },
        )

    payload: dict[str, Any] = {
        "title": title,
        "authors": authors,
        "tags": tags,
        "chapters": chapters_out,
    }
    language = metadata.get("language")
    if isinstance(language, str) and language.strip():
        payload["language"] = language.strip()
    description = metadata.get("description")
    if isinstance(description, str) and description.strip():
        payload["description"] = description.strip()
    return payload
