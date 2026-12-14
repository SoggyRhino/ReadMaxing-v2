import argparse
import json
import questionary
import sys
import urllib.error
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value, set_env_value
from typing import Any, Sequence


def redeem_pairing_code(
    worker_url: str,
    *,
    code: str,
    device_name: str,
) -> dict[str, Any]:
    base_url = worker_url.rstrip("/")
    redeem_url = f"{base_url}/auth/redeem"
    body = {
        "code": code,
        "device_name": device_name,
    }
    req = urllib.request.Request(
        redeem_url,
        data=json.dumps(body).encode("utf-8"),
        method="POST",
        headers={
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def run_redeem(
    *,
    device_name: str,
    code: str,
    worker_url: str | None = None,
) -> int:
    resolved_url = (worker_url or get_env_value("WORKER_URL")).strip().rstrip("/")
    if not resolved_url:
        print(
            "WORKER_URL is not set in environment or .env.local (or pass --url)",
            file=sys.stderr,
        )
        return 1

    cleaned_name = device_name.strip()
    if not cleaned_name:
        print("Device name is required.", file=sys.stderr)
        return 1

    cleaned_code = code.strip()
    if not cleaned_code:
        print("Pairing code is required.", file=sys.stderr)
        return 1

    try:
        data = redeem_pairing_code(
            resolved_url,
            code=cleaned_code,
            device_name=cleaned_name,
        )
    except urllib.error.HTTPError as exc:
        detail = exc.reason
        try:
            raw = exc.read().decode("utf-8")
            parsed = json.loads(raw)
            if isinstance(parsed, dict) and parsed.get("error"):
                detail = str(parsed["error"])
        except Exception:
            pass
        print(f"HTTP {exc.code} from {resolved_url}/auth/redeem: {detail}", file=sys.stderr)
        return 1
    except urllib.error.URLError as exc:
        print(f"Failed to reach {resolved_url}/auth/redeem: {exc.reason}", file=sys.stderr)
        return 1

    role = str(data.get("role", ""))
    token = str(data.get("token", ""))
    env_key = "ADMIN_TOKEN" if role.upper() == "ADMIN" else "WORKER_TOKEN"

    saved_path = set_env_value(env_key, token) if token else None

    print()
    print(f"Name  : {data.get('name', cleaned_name)}")
    print(f"Role  : {role}")
    print(f"ID    : {data.get('id', '')}")
    print(f"Token : {token}")
    if saved_path is not None:
        print(f"Saved {env_key} to {saved_path}")
    print()
    return 0


class CloudflareRedeemCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="redeem",
            description="Redeem pairing code for token",
        )

    def execute(self, args: Sequence[str] = ()) -> int:
        if args:
            return main(args)
        return self.run()

    def run(self) -> int:
        if not (sys.stdin.isatty() and sys.stdout.isatty()):
            print(
                "Interactive redeem requires a TTY. Use: just cli cf redeem --name "
                "<name> --code <code>",
                file=sys.stderr,
            )
            return 1

        device_name = questionary.text("Device name:").ask()
        if device_name is None:
            return 0

        code = questionary.text("Pairing code:").ask()
        if code is None:
            return 0

        return run_redeem(device_name=device_name, code=code)


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just cli cf redeem",
        description="Redeem a pairing code for a device bearer token.",
    )
    parser.add_argument(
        "--name",
        required=True,
        help="Device name for the issued token.",
    )
    parser.add_argument("--code", required=True, help="Single-use pairing code.")
    parser.add_argument("--url", default=None, help="Override WORKER_URL.")
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)
    return run_redeem(
        device_name=args.name,
        code=args.code,
        worker_url=args.url,
    )


if __name__ == "__main__":
    raise SystemExit(main())
