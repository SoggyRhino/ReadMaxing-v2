import argparse
import sys
from api.auth import redeem_pairing_code
from api.client import ApiError, ConfigError, EdgeClient, ValidationError
from commands.base import Command
from typing import Sequence
from ui.prompts import UserCancelled, prompt_text


def run_redeem(
    *,
    device_name: str,
    code: str,
    worker_url: str | None = None,
    short: bool = False,
    save_to_env: bool = True,
) -> int:
    client = EdgeClient.from_env(
        require_auth=False,
        worker_url=worker_url,
        url_hint="or pass --url",
    )
    data, env_key, saved_path = redeem_pairing_code(
        client,
        code=code,
        device_name=device_name,
        save_to_env=save_to_env,
    )

    if short:
        print(str(data.get("token", "")))
        return 0

    print()
    print(f"Name  : {data.get('name', device_name.strip())}")
    print(f"Role  : {data.get('role', '')}")
    print(f"ID    : {data.get('id', '')}")
    print(f"Token : {data.get('token', '')}")
    if saved_path is not None:
        print(f"Saved {env_key} to {saved_path}")
    print()
    return 0


class CloudflareRedeemCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="redeem",
            description="Redeem pairing code for token",
            requires_tty=True,
            tty_error=(
                "Interactive redeem requires a TTY. Use: just cli cf redeem "
                "--name <name> --code <code>"
            ),
        )

    def execute(self, args: Sequence[str] = ()) -> int:
        if args:
            return main(args)
        result = super().execute()
        return 0 if result is None else result

    def run(self) -> int:
        device_name = prompt_text("Device name:")
        code = prompt_text("Pairing code:")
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
    parser.add_argument(
        "-s",
        "--short",
        action="store_true",
        help="Print only the issued bearer token (for scripting).",
    )
    parser.add_argument(
        "--no-save",
        action="store_true",
        help="Do not write the issued token into local .env.local.",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)
    return run_redeem(
        device_name=args.name,
        code=args.code,
        worker_url=args.url,
        short=args.short,
        save_to_env=not args.no_save,
    )


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except UserCancelled:
        raise SystemExit(0)
    except (ConfigError, ValidationError, ApiError) as exc:
        print(str(exc), file=sys.stderr)
        raise SystemExit(1)
