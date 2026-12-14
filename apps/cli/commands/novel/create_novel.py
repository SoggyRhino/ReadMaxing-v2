import argparse
import json
import os
import questionary
import subprocess
import sys
import urllib.error
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from pathlib import Path
from typing import Any, Sequence

REPO_ROOT = Path(__file__).resolve().parents[4]


def _epub_cli_binary() -> Path:
    bin_name = "epub-cli.bat" if os.name == "nt" else "epub-cli"
    return (REPO_ROOT / "tools" / "epub-cli" / "build" / "install" / "epub-cli" /
            "bin" / bin_name)


def _gradle_wrapper() -> Path:
    return REPO_ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")


def ensure_epub_cli_built() -> Path:
    binary = _epub_cli_binary()
    if binary.is_file():
        return binary

    gradlew = _gradle_wrapper()
    if not gradlew.is_file():
        raise RuntimeError(f"Gradle wrapper not found at {gradlew}")

    print("Building :tools:epub-cli (installDist)...")
    proc = subprocess.run(
        [str(gradlew), ":tools:epub-cli:installDist"],
        cwd=str(REPO_ROOT),
        check=False,
    )
    if proc.returncode != 0 or not binary.is_file():
        raise RuntimeError("Failed to build :tools:epub-cli via Gradle")
    return binary


def parse_epub_with_cli(epub_path: Path, *, simplify_html: bool = False) -> dict[
    str,
    Any,
]:
    binary = ensure_epub_cli_built()

    cmd = [str(binary), str(epub_path)]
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


def _format_size(num_bytes: int) -> str:
    if num_bytes < 1024:
        return f"{num_bytes} B"
    if num_bytes < 1024 * 1024:
        return f"{num_bytes / 1024:.1f} KB"
    return f"{num_bytes / (1024 * 1024):.2f} MB"


def print_parse_summary(parsed: dict[str, Any], *, simplify_html: bool) -> None:
    title = str(parsed.get("title") or "").strip() or "(untitled)"
    authors = [str(a).strip() for a in (parsed.get("authors") or []) if str(a).strip()]
    tags = [str(t).strip() for t in (parsed.get("tags") or []) if str(t).strip()]
    chapters = parsed.get("chapters") or []
    file_hash = str(parsed.get("hash") or "")

    total_bytes = sum(
        len(str(ch.get("raw_content") or "").encode("utf-8")) for ch in chapters
    )

    print()
    print("EPUB Parse Summary")
    print("------------------")
    print(f"Title          : {title}")
    print(f"Author(s)      : {', '.join(authors) if authors else '(none)'}")
    if tags:
        print(f"Tags           : {', '.join(tags)}")
    print(f"Chapters       : {len(chapters)} ({_format_size(total_bytes)} text)")
    if chapters:
        first_title = chapters[0].get("chapter_title") or "(untitled)"
        print(f"First chapter  : #1 {first_title}")
        if len(chapters) > 1:
            last_ch = chapters[-1]
            last_num = last_ch.get("chapter_number", len(chapters))
            last_title = last_ch.get("chapter_title") or "(untitled)"
            print(f"Last chapter   : #{last_num} {last_title}")
    print(f"Simplify HTML  : {'yes' if simplify_html else 'no'}")
    if file_hash:
        print(f"SHA-256        : {file_hash[:16]}...")
    print()


def upload_novel(
    worker_url: str,
    auth_token: str,
    parsed: dict[str, Any],
    *,
    simplify_html: bool,
) -> dict[str, Any]:
    title = str(parsed.get("title") or "").strip()
    if not title:
        raise ValueError("Parsed EPUB has an empty title")

    chapters = parsed.get("chapters") or []
    if not chapters:
        raise ValueError("Parsed EPUB contains no chapters")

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

    url = f"{worker_url.rstrip('/')}/novels"
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        method="POST",
        headers={
            "Authorization": f"Bearer {auth_token}",
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read().decode("utf-8"))


def run_create_novel(*, epub_path: Path, simplify_html: bool = False) -> int:
    resolved_path = epub_path.expanduser().resolve()
    if not resolved_path.is_file():
        print(f"EPUB file not found: {resolved_path}", file=sys.stderr)
        return 1

    try:
        parsed = parse_epub_with_cli(resolved_path, simplify_html=simplify_html)
    except RuntimeError as exc:
        print(str(exc), file=sys.stderr)
        return 1

    print_parse_summary(parsed, simplify_html=simplify_html)

    worker_url = get_env_value("WORKER_URL").strip().rstrip("/")
    if not worker_url:
        print("WORKER_URL is not set in environment or .env.local", file=sys.stderr)
        return 1

    auth_token = get_env_value("ADMIN_TOKEN").strip()
    if not auth_token:
        print("ADMIN_TOKEN is not set in environment or .env.local", file=sys.stderr)
        return 1

    if not sys.stdin.isatty():
        print("Confirmation requires an interactive terminal.", file=sys.stderr)
        return 1

    try:
        answer = input(
            f"Press Enter to upload to {worker_url}/novels (or type 'n' / Ctrl+C to "
            f"cancel): ",
        ).strip().lower()
    except (KeyboardInterrupt, EOFError):
        print("\nUpload cancelled.")
        return 0
    if answer not in ("", "y", "yes"):
        print("Upload cancelled.")
        return 0

    try:
        created = upload_novel(
            worker_url,
            auth_token,
            parsed,
            simplify_html=simplify_html,
        )
    except ValueError as exc:
        print(f"Cannot upload novel: {exc}", file=sys.stderr)
        return 1
    except urllib.error.HTTPError as exc:
        detail = exc.reason
        try:
            raw = exc.read().decode("utf-8")
            err_body = json.loads(raw)
            if isinstance(err_body, dict) and err_body.get("error"):
                detail = str(err_body["error"])
        except Exception:
            pass
        print(f"HTTP {exc.code} from {worker_url}/novels: {detail}", file=sys.stderr)
        return 1
    except urllib.error.URLError as exc:
        print(f"Failed to reach {worker_url}/novels: {exc.reason}", file=sys.stderr)
        return 1

    print(
        f"Uploaded novel '{created.get('title')}' "
        f"(id={created.get('id')}, chapters={created.get('chapter_count')}).",
    )
    return 0


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just cli novel create",
        description="Parse an EPUB via tools/epub-cli and upload it to the Cloudflare "
                    "Edge API.",
    )
    parser.add_argument(
        "file",
        nargs="?",
        help="Path to the .epub file.",
    )
    parser.add_argument(
        "--simplify-html",
        action="store_true",
        help="Simplify chapter HTML content before uploading.",
    )
    return parser


class CreateNovelCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="create",
            description="Upload from EPUB",
            aliases=("create-novel",),
        )

    def execute(self, args: Sequence[str] = ()) -> int:
        if args:
            return main(args)
        return self.run()

    def run(self) -> int:
        if not (sys.stdin.isatty() and sys.stdout.isatty()):
            print(
                "Interactive mode requires a TTY. Use: just cli novel create "
                "<file.epub>",
                file=sys.stderr,
            )
            return 1

        file_str = questionary.path("Path to EPUB file:").ask()
        if not file_str:
            return 0

        simplify = questionary.confirm("Simplify chapter HTML?", default=False).ask()
        if simplify is None:
            return 0

        return run_create_novel(
            epub_path=Path(file_str),
            simplify_html=bool(simplify),
        )


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    if not args.file:
        if sys.stdin.isatty() and sys.stdout.isatty():
            return CreateNovelCommand().run()
        parser.error("file is required when running non-interactively")

    return run_create_novel(
        epub_path=Path(args.file),
        simplify_html=args.simplify_html,
    )
