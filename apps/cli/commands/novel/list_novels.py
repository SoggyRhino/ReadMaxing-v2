from __future__ import annotations

import json
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from typing import Any

import questionary

from commands.base import Command
from commands.cloudflare.env import get_env_value

PAGE_LIMIT = 20


def fetch_novels_page(
    worker_url: str,
    auth_token: str,
    *,
    page: int = 1,
    limit: int = PAGE_LIMIT,
) -> dict[str, Any]:
    query = urllib.parse.urlencode({"page": page, "limit": limit})
    url = f"{worker_url.rstrip('/')}/novels?{query}"
    req = urllib.request.Request(
        url,
        method="GET",
        headers={
            "Authorization": f"Bearer {auth_token}",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def print_novel_summary(novel: dict[str, Any]) -> None:
    title = str(novel.get("title") or "(untitled)")
    author = novel.get("author") or "(none)"
    chapter_count = novel.get("chapter_count", 0)
    novel_id = novel.get("id", "")
    created_at = novel.get("created_at")
    metadata = novel.get("metadata") if isinstance(novel.get("metadata"), dict) else {}

    print()
    print("Novel Summary")
    print("-------------")
    print(f"Title    : {title}")
    print(f"Author   : {author}")
    print(f"Chapters : {chapter_count}")
    print(f"ID       : {novel_id}")
    if isinstance(created_at, (int, float)):
        created_utc = datetime.fromtimestamp(created_at, tz=timezone.utc).strftime(
            "%Y-%m-%d %H:%M:%S UTC",
        )
        print(f"Created  : {created_utc}")

    tags = metadata.get("tags")
    if isinstance(tags, list) and tags:
        print(f"Tags     : {', '.join(str(t) for t in tags)}")
    if "simplify_html" in metadata:
        print(f"HTML     : {'simplified' if metadata['simplify_html'] else 'raw'}")
    file_hash = metadata.get("hash")
    if isinstance(file_hash, str) and file_hash:
        print(f"SHA-256  : {file_hash[:16]}...")
    print()


def _format_choice_label(novel: dict[str, Any]) -> str:
    title = str(novel.get("title") or "(untitled)")
    author = novel.get("author")
    chapters = novel.get("chapter_count", 0)
    chapter_word = "chapter" if chapters == 1 else "chapters"
    if author:
        return f"{title} — {author} ({chapters} {chapter_word})"
    return f"{title} ({chapters} {chapter_word})"


class ListNovelsCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="list",
            description="List novels in the database",
            aliases=("list-novels",),
        )

    def run(self) -> int:
        worker_url = get_env_value("WORKER_URL").strip().rstrip("/")
        if not worker_url:
            print("WORKER_URL is not set in environment or .env.local", file=sys.stderr)
            return 1

        auth_token = get_env_value("ADMIN_TOKEN").strip()
        if not auth_token:
            print("ADMIN_TOKEN is not set in environment or .env.local", file=sys.stderr)
            return 1

        page = 1
        while True:
            try:
                data = fetch_novels_page(worker_url, auth_token, page=page, limit=PAGE_LIMIT)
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

            novels = data.get("novels") or []
            pagination = data.get("pagination") or {}
            total = int(pagination.get("total", len(novels)))
            total_pages = int(pagination.get("total_pages", 1 if novels else 0))

            if total == 0 or not novels:
                print("No novels in the database.")
                return 0

            if not (sys.stdin.isatty() and sys.stdout.isatty()):
                for novel in novels:
                    print(f"{novel.get('id', '')}  {_format_choice_label(novel)}")
                return 0

            choices: list[questionary.Choice] = [
                questionary.Choice(title=_format_choice_label(novel), value=novel)
                for novel in novels
            ]
            if pagination.get("has_next"):
                choices.append(questionary.Choice(title="Next page ->", value="__next__"))
            if pagination.get("has_prev"):
                choices.append(questionary.Choice(title="<- Previous page", value="__prev__"))

            prompt = f"Novels (page {page}/{max(total_pages, 1)}, {total} total):"
            selected = questionary.select(prompt, choices=choices).ask()
            if selected is None:
                return 0
            if selected == "__next__":
                page += 1
                continue
            if selected == "__prev__":
                page = max(1, page - 1)
                continue

            print_novel_summary(selected)
            return 0
