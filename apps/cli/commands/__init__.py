from commands.ai.ai import AICommand, AddProviderKeyCommand
from commands.base import Command, pick_command
from commands.cloudflare.cloudflare import CloudflareCommand
from commands.cloudflare.health import CloudflareHealthCommand
from commands.cloudflare.pair import CloudflarePairCommand
from commands.cloudflare.redeem import CloudflareRedeemCommand
from commands.help import HelpCommand
from commands.novel.create_novel import CreateNovelCommand
from commands.novel.list_novels import ListNovelsCommand
from commands.novel.novel import NovelCommand
from commands.stage.create_ai_stage import CreateAIStageCommand
from commands.stage.create_regex_stage import CreateRegexStageCommand
from commands.stage.create_tts_engine import CreateTTSEngineCommand
from commands.stage.create_tts_stage import CreateTTSStageCommand
from commands.stage.list_stages import ListStagesCommand
from commands.stage.stage import CreateStageCommand, StageCommand

COMMANDS: list[Command] = [
    HelpCommand(),
    CloudflareCommand(),
    NovelCommand(),
    StageCommand(),
    AICommand(),
]

__all__ = [
    "AICommand",
    "AddProviderKeyCommand",
    "COMMANDS",
    "CloudflareCommand",
    "CloudflareHealthCommand",
    "CloudflarePairCommand",
    "CloudflareRedeemCommand",
    "Command",
    "CreateAIStageCommand",
    "CreateNovelCommand",
    "CreateRegexStageCommand",
    "CreateStageCommand",
    "CreateTTSEngineCommand",
    "CreateTTSStageCommand",
    "HelpCommand",
    "ListNovelsCommand",
    "ListStagesCommand",
    "NovelCommand",
    "StageCommand",
    "pick_command",
]
