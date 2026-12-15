import questionary
import sys
from typing import Sequence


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
    ):
        self.name = name
        self.description = description
        self.aliases = aliases
        self.subcommands = subcommands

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
            if not (sys.stdin.isatty() and sys.stdout.isatty()):
                print(self.display_title)
                for sub in self.subcommands:
                    print(f"  {sub.display_title}")
                return 0
            chosen = pick_command(self.subcommands, f"{self.name}:")
            if chosen is None:
                return 0
            return chosen.execute()
        return self.run()

    def run(self) -> int | None:
        raise NotImplementedError(
            f"{type(self).__name__} must implement run() or define subcommands",
        )
