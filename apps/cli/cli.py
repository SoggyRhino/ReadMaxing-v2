import sys
from api.client import ApiError, ConfigError, ValidationError
from commands import COMMANDS, HelpCommand, pick_command
from typing import Sequence
from ui.prompts import UserCancelled, is_tty


def main(argv: Sequence[str] | None = None) -> int:
    args = list(sys.argv[1:] if argv is None else argv)
    try:
        if not args:
            if not is_tty():
                HelpCommand().run()
                return 0
            chosen = pick_command(COMMANDS)
            if chosen is None:
                return 0
            result = chosen.execute()
            return 0 if result is None else result

        token = args[0]
        for cmd in COMMANDS:
            if cmd.matches(token):
                result = cmd.execute(args[1:])
                return 0 if result is None else result

        print(f"Unknown command: {token}\n", file=sys.stderr)
        HelpCommand().run()
        return 1
    except UserCancelled:
        return 0
    except (ConfigError, ValidationError, ApiError, RuntimeError) as exc:
        print(str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
