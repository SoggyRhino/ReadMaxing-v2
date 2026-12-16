import json
import os
import subprocess
from api.client import EdgeClient, ValidationError
from api.env import REPO_ROOT
from pathlib import Path
from typing import Any, Callable


def _epub_cli_binary() -> Path:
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


def ensure_epub_cli_built(
    *,
    on_build_start: Callable[[], None] | None = None,
) -> Path:
    binary = _epub_cli_binary()
    if binary.is_file():
        return binary

    gradlew = _gradle_wrapper()
    if not gradlew.is_file():
        raise RuntimeError(f"Gradle wrapper not found at {gradlew}")

    if on_build_start is not None:
        on_build_start()

    proc = subprocess.run(
        [str(gradlew), ":tools:epub-cli:installDist"],
        cwd=str(REPO_ROOT),
        check=False,
    )
    if proc.returncode != 0 or not binary.is_file():
        raise RuntimeError("Failed to build :tools:epub-cli via Gradle")
    return binary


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
    cmd = [str(binary), str(resolved_path)]
    if simplify_html:
        cmd.append("--simplify-html")

    proc = subprocess.run(
        cmd,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )

    if proc.returncode != 0:
        detail = (
            proc.stderr.strip() or proc.stdout.strip() or f"exit code {proc.returncode}"
        )
        try:
            err_json = json.loads(detail)
            if isinstance(err_json, dict) and err_json.get("error"):
                detail = str(err_json["error"])
        except Exception:
            pass
        raise RuntimeError(f"epub-cli failed: {detail}")

    try:
        parsed = json.loads(proc.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"epub-cli returned invalid JSON: {exc}") from exc

    if not isinstance(parsed, dict):
        raise RuntimeError("epub-cli returned unexpected JSON payload")
    return parsed


def upload_novel(
    client: EdgeClient,
    parsed: dict[str, Any],
    *,
    simplify_html: bool,
) -> dict[str, Any]:
    title = str(parsed.get("title") or "").strip()
    if not title:
        raise ValidationError("Cannot upload novel: Parsed EPUB has an empty title")

    chapters = parsed.get("chapters") or []
    if not chapters:
        raise ValidationError("Cannot upload novel: Parsed EPUB contains no chapters")

    authors = [str(a).strip() for a in (parsed.get("authors") or []) if str(a).strip()]
    tags = [str(t).strip() for t in (parsed.get("tags") or []) if str(t).strip()]
    file_hash = str(parsed.get("hash") or "")

    payload: dict[str, Any] = {
        "title": title,
        "author": ", ".join(authors) if authors else None,
        "metadata": {
            "authors": authors,
            "tags": tags,
            "hash": file_hash,
            "simplify_html": simplify_html,
        },
        "chapters": chapters,
    }
    return client.post("/novels", payload, timeout=120)


def list_novels(
    client: EdgeClient,
    *,
    page: int = 1,
    limit: int = 20,
) -> dict[str, Any]:
    return client.get("/novels", params={"page": page, "limit": limit})
