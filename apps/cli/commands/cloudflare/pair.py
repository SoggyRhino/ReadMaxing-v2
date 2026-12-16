import argparse
import json
import questionary
import segno
import sys
from api.auth import mint_pairing_code
from api.client import ApiError, ConfigError, EdgeClient, ValidationError
from commands.base import Command
from typing import Sequence
from ui.formatters import format_utc_timestamp
from ui.prompts import UserCancelled, is_tty, prompt_optional_text, prompt_select


def _supports_utf8_stdout() -> bool:
    if hasattr(sys.stdout, "reconfigure"):
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except Exception:
            pass
    encoding = (sys.stdout.encoding or "").lower()
    return "utf" in encoding


def render_terminal_qr(payload: str, *, use_ansi: bool | None = None) -> str:
    qr = segno.make(payload, error="m")
    matrix = [list(row) for row in qr.matrix_iter(scale=1, border=2)]

    if not _supports_utf8_stdout():
        return "\n".join(
            "".join("##" if cell else "  " for cell in row) for row in matrix
        )

    ansi = sys.stdout.isatty() if use_ansi is None else use_ansi
    lines: list[str] = []
    width = len(matrix[0]) if matrix else 0

    for y in range(0, len(matrix), 2):
        top_row = matrix[y]
        bottom_row = matrix[y + 1] if y + 1 < len(matrix) else [0] * width
        chars: list[str] = []
        for top, bottom in zip(top_row, bottom_row):
            if ansi:
                if top and bottom:
                    chars.append("\u2588")
                elif top and not bottom:
                    chars.append("\u2580")
                elif not top and bottom:
                    chars.append("\u2584")
                else:
                    chars.append(" ")
            else:
                if not top and not bottom:
                    chars.append("\u2588")
                elif not top and bottom:
                    chars.append("\u2580")
                elif top and not bottom:
                    chars.append("\u2584")
                else:
                    chars.append(" ")

        line = "".join(chars)
        lines.append(f"\x1b[30;47m{line}\x1b[0m" if ansi else line)

    return "\n".join(lines)


def run_pair(
    *,
    role: str,
    label: str | None = None,
    worker_url: str | None = None,
    auth_token: str | None = None,
    short: bool = False,
) -> int:
    client = EdgeClient.from_env(
        require_auth=True,
        allow_bootstrap=True,
        worker_url=worker_url,
        auth_token=auth_token,
        url_hint="or pass --url",
        token_hint="or pass --token",
    )
    data = mint_pairing_code(client, role=role, label=label)

    code = str(data["code"])
    if short:
        print(code)
        return 0
    granted_role = str(data.get("role", role.upper()))
    expires_in = int(data.get("expires_in", 300))
    expires_at = data.get("expires_at")
    qr_payload = json.dumps(
        {"url": client.worker_url, "code": code},
        separators=(",", ":"),
    )

    print()
    print(render_terminal_qr(qr_payload))
    print()
    print(f"Pairing Code : {code}")
    print(f"Role         : {granted_role}")
    if data.get("label"):
        print(f"Label        : {data['label']}")
    print(f"Edge URL     : {client.worker_url}")
    if isinstance(expires_at, (int, float)):
        print(f"Expires      : in {expires_in}s ({format_utc_timestamp(expires_at)})")
    else:
        print(f"Expires      : in {expires_in}s")
    print(f"QR Payload   : {qr_payload}")
    print()
    return 0


class CloudflarePairCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="pair",
            description="Generate pairing code & QR",
            requires_tty=True,
            tty_error="Interactive pairing requires a TTY. Use: just cli cf pair --role admin",
        )

    def execute(self, args: Sequence[str] = ()) -> int:
        if args:
            return main(args)
        result = super().execute()
        return 0 if result is None else result

    def run(self) -> int:
        role = prompt_select(
            "Select token role to pair:",
            [
                questionary.Choice(title="ADMIN (phone / full management)", value="ADMIN"),
                questionary.Choice(title="WORKER (compute node)", value="WORKER"),
            ],
        )
        label = prompt_optional_text(
            "Optional label hint (e.g. pixel, oracle-vm-1):",
        )
        return run_pair(role=role, label=label)


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just pair",
        description="Mint a single-use pairing code and render a terminal QR code.",
    )
    parser.add_argument(
        "--role",
        choices=["admin", "worker", "ADMIN", "WORKER"],
        help="Role for the paired device token (admin or worker).",
    )
    parser.add_argument(
        "--label",
        default=None,
        help="Optional label hint stored with the pairing code (e.g. pixel, oracle-vm-1).",
    )
    parser.add_argument(
        "--url",
        default=None,
        help="Override WORKER_URL (e.g. http://localhost:8787).",
    )
    parser.add_argument(
        "--token",
        default=None,
        help="Override ADMIN_TOKEN / BOOTSTRAP_SECRET with an explicit ADMIN Bearer token or bootstrap secret.",
    )
    parser.add_argument(
        "-s",
        "--short",
        action="store_true",
        help="Print only the raw pairing code (for scripting).",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    if not args.role:
        if is_tty():
            return CloudflarePairCommand().execute()
        parser.error(
            "--role is required when running non-interactively (e.g. --role admin)",
        )

    return run_pair(
        role=args.role.upper(),
        label=args.label,
        worker_url=args.url,
        auth_token=args.token,
        short=args.short,
    )


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except UserCancelled:
        raise SystemExit(0)
    except (ConfigError, ValidationError, ApiError) as exc:
        print(str(exc), file=sys.stderr)
        raise SystemExit(1)
