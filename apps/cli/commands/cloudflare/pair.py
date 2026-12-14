import argparse
import json
import questionary
import segno
import sys
import urllib.error
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from datetime import datetime, timezone
from typing import Sequence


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
                # Black foreground (30) on white background (47)
                if top and bottom:
                    chars.append("\u2588")
                elif top and not bottom:
                    chars.append("\u2580")
                elif not top and bottom:
                    chars.append("\u2584")
                else:
                    chars.append(" ")
            else:
                # Inverted for dark terminals without ANSI escapes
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


def mint_pairing_code(
    worker_url: str,
    auth_token: str,
    role: str,
    label: str | None = None,
) -> dict:
    base_url = worker_url.rstrip("/")
    pair_url = f"{base_url}/auth/pair"
    body: dict[str, str] = {"role": role.upper()}
    if label:
        body["label"] = label

    req = urllib.request.Request(
        pair_url,
        data=json.dumps(body).encode("utf-8"),
        method="POST",
        headers={
            "Authorization": f"Bearer {auth_token}",
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def run_pair(
    *,
    role: str,
    label: str | None = None,
    worker_url: str | None = None,
    auth_token: str | None = None,
) -> int:
    resolved_url = (worker_url or get_env_value("WORKER_URL")).strip().rstrip("/")
    if not resolved_url:
        print(
            "WORKER_URL is not set in environment or .env.local (or pass --url)",
            file=sys.stderr,
        )
        return 1

    resolved_token = (
            auth_token
            or get_env_value("ADMIN_TOKEN")
            or get_env_value("BOOTSTRAP_SECRET")
    ).strip()
    if not resolved_token:
        print(
            "ADMIN_TOKEN or BOOTSTRAP_SECRET is not set in environment or .env.local "
            "(or pass --token)",
            file=sys.stderr,
        )
        return 1

    try:
        data = mint_pairing_code(resolved_url, resolved_token, role, label)
    except urllib.error.HTTPError as exc:
        detail = exc.reason
        try:
            raw = exc.read().decode("utf-8")
            parsed = json.loads(raw)
            if isinstance(parsed, dict) and parsed.get("error"):
                detail = str(parsed["error"])
        except Exception:
            pass
        print(
            f"HTTP {exc.code} from {resolved_url}/auth/pair: {detail}",
            file=sys.stderr,
        )
        return 1
    except urllib.error.URLError as exc:
        print(f"Failed to reach {resolved_url}/auth/pair: {exc.reason}", file=sys.stderr)
        return 1

    code = str(data["code"])
    granted_role = str(data.get("role", role.upper()))
    expires_in = int(data.get("expires_in", 300))
    expires_at = data.get("expires_at")
    qr_payload = json.dumps({"url": resolved_url, "code": code}, separators=(",", ":"))

    print()
    print(render_terminal_qr(qr_payload))
    print()
    print(f"Pairing Code : {code}")
    print(f"Role         : {granted_role}")
    if data.get("label"):
        print(f"Label        : {data['label']}")
    print(f"Edge URL     : {resolved_url}")
    if isinstance(expires_at, (int, float)):
        exp_utc = datetime.fromtimestamp(expires_at, tz=timezone.utc).strftime(
            "%Y-%m-%d %H:%M:%S UTC",
        )
        print(f"Expires      : in {expires_in}s ({exp_utc})")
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
        )

    def execute(self, args: Sequence[str] = ()) -> int:
        if args:
            return main(args)
        return self.run()

    def run(self) -> int:
        if not (sys.stdin.isatty() and sys.stdout.isatty()):
            print("Interactive pairing requires a TTY. Use: just cli cf pair --role admin", file=sys.stderr)
            return 1

        role = questionary.select(
            "Select token role to pair:",
            choices=[
                questionary.Choice(title="ADMIN (phone / full management)", value="ADMIN"),
                questionary.Choice(title="WORKER (compute node)", value="WORKER"),
            ],
        ).ask()
        if not role:
            return 0

        label = (
            questionary.text("Optional label hint (e.g. pixel, oracle-vm-1):").ask()
        )
        if label is None:
            return 0

        return run_pair(role=role, label=label.strip() or None)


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
        help="Optional label hint stored with the pairing code (e.g. pixel, "
             "oracle-vm-1).",
    )
    parser.add_argument(
        "--url",
        default=None,
        help="Override WORKER_URL (e.g. http://localhost:8787).",
    )
    parser.add_argument(
        "--token",
        default=None,
        help="Override ADMIN_TOKEN / BOOTSTRAP_SECRET with an explicit ADMIN Bearer "
             "token or bootstrap secret.",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    if not args.role:
        if sys.stdin.isatty() and sys.stdout.isatty():
            return CloudflarePairCommand().run()
        parser.error(
            "--role is required when running non-interactively (e.g. --role admin)",
        )

    return run_pair(
        role=args.role.upper(),
        label=args.label,
        worker_url=args.url,
        auth_token=args.token,
    )


if __name__ == "__main__":
    raise SystemExit(main())
