from api.client import EdgeClient
from api.cursors import trigger_feeder
from commands.base import Command
from ui.formatters import print_feed_summary


class TriggerCursorCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="trigger",
            description="Top up queue window now",
            aliases=("feed", "topup"),
        )

    def run(self) -> int:
        client = EdgeClient.from_env()
        result = trigger_feeder(client)
        print_feed_summary(result.get("feed"))
        return 0
