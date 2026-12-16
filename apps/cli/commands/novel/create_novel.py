import argparse
from api.client import EdgeClient
from api.novels import parse_epub_with_cli, upload_novel
from commands.base import Command
from pathlib import Path
from typing import Sequence
from ui.formatters import print_epub_parse_summary
from ui.prompts import confirm_action, is_tty, prompt_confirm, prompt_path


def run_create_novel(*, epub_path: Path, simplify_html: bool = False) -> int:
    parsed = parse_epub_with_cli(
        epub_path,
        simplify_html=simplify_html,
        on_build_start=lambda: print("Building :tools:epub-cli (installDist)..."),
    )
    print_epub_parse_summary(parsed, simplify_html=simplify_html)

    client = EdgeClient.from_env()
    confirm_action(
        f"upload to {client.url('/novels')}",
        cancel_message="Upload cancelled.",
    )

    created = upload_novel(client, parsed, simplify_html=simplify_html)
    print(
        f"Uploaded novel '{created.get('title')}' "
        f"(id={created.get('id')}, chapters={created.get('chapter_count')}).",
    )
    return 0


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just cli novel create",
        description="Parse an EPUB via tools/epub-cli and upload it to the Cloudflare Edge API.",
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
            requires_tty=True,
            tty_error="Interactive mode requires a TTY. Use: just cli novel create <file.epub>",
        )

    def execute(self, args: Sequence[str] = ()) -> int:
        if args:
            return main(args)
        result = super().execute()
        return 0 if result is None else result

    def run(self) -> int:
        file_str = prompt_path("Path to EPUB file:")
        simplify = prompt_confirm("Simplify chapter HTML?", default=False)
        return run_create_novel(epub_path=Path(file_str), simplify_html=simplify)


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    if not args.file:
        if is_tty():
            return CreateNovelCommand().execute()
        parser.error("file is required when running non-interactively")

    return run_create_novel(
        epub_path=Path(args.file),
        simplify_html=args.simplify_html,
    )
