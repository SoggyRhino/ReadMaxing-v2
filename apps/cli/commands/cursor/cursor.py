from commands.base import Command
from commands.cursor.create_cursor import CreateCursorCommand
from commands.cursor.delete_cursor import DeleteCursorCommand
from commands.cursor.list_cursors import ListCursorsCommand
from commands.cursor.seek_cursor import SeekCursorCommand
from commands.cursor.trigger_cursor import TriggerCursorCommand
from commands.cursor.update_cursor import UpdateCursorCommand


class CursorCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="cursor",
            description="Novel processing cursors",
            aliases=("cursors",),
            subcommands=[
                CreateCursorCommand(),
                ListCursorsCommand(),
                SeekCursorCommand(),
                UpdateCursorCommand(),
                DeleteCursorCommand(),
                TriggerCursorCommand(),
            ],
        )
