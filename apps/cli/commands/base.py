import questionary
import sys
from api.client import ApiError, ConfigError, ValidationError
from typing import Sequence
from ui.prompts import UserCancelled, is_tty


def pick_command(
    commands: Sequence["Command"],
    prompt: str = "Select a command:",
) -> "Command | None":
    if not commands:
        return None
    choices = [
        questionary.Choice(title=cmd.display_title, value=cmd)
        for cmd in commands
    ]
    return questionary.select(prompt, choices=choices).ask()


class Command:
    def __init__(
        self,
        name: str,
        description: str = "",
        aliases: Sequence[str] = (),
        subcommands: Sequence["Command"] = (),
        requires_tty: bool = False,
        tty_error: str = "Interactive input requires a TTY.",
    ):
        self.name = name
        self.description = description
        self.aliases = aliases
        self.subcommands = subcommands
        self.requires_tty = requires_tty
        self.tty_error = tty_error

    def matches(self, token: str) -> bool:
        return token == self.name or token in self.aliases

    @property
    def label(self) -> str:
        return ", ".join((self.name, *self.aliases))

    @property
    def display_title(self) -> str:
        return f"{self.name} ({self.description})" if self.description else self.name

    def execute(self, args: Sequence[str] = ()) -> int | None:
        if self.subcommands:
            if args:
                sub_token = args[0]
                for sub in self.subcommands:
                    if sub.matches(sub_token):
                        return sub.execute(args[1:])
                print(
                    f"Unknown subcommand for {self.name}: {sub_token}",
                    file=sys.stderr,
                )
                for sub in self.subcommands:
                    print(f"  {sub.display_title}", file=sys.stderr)
                return 1
            if not is_tty():
                print(self.display_title)
                for sub in self.subcommands:
                    print(f"  {sub.display_title}")
                return 0
            chosen = pick_command(self.subcommands, f"{self.name}:")
            if chosen is None:
                return 0
            return chosen.execute()

        if self.requires_tty and not is_tty():
            print(self.tty_error, file=sys.stderr)
            return 1

        try:
            return self.run()
        except UserCancelled:
            return 0
        except (ConfigError, ValidationError, ApiError, RuntimeError) as exc:
            print(str(exc), file=sys.stderr)
            return 1

    def run(self) -> int | None:
        raise NotImplementedError(
            f"{type(self).__name__} must implement run() or define subcommands",
        )
