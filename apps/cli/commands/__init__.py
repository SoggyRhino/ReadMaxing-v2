from commands.ai.ai import AICommand, AddProviderKeyCommand
from commands.base import Command, pick_command
from commands.cloudflare.cloudflare import CloudflareCommand
from commands.cloudflare.health import CloudflareHealthCommand
from commands.cloudflare.pair import CloudflarePairCommand
from commands.cloudflare.redeem import CloudflareRedeemCommand
from commands.cursor.create_cursor import CreateCursorCommand
from commands.cursor.cursor import CursorCommand
from commands.cursor.delete_cursor import DeleteCursorCommand
from commands.cursor.list_cursors import ListCursorsCommand
from commands.cursor.seek_cursor import SeekCursorCommand
from commands.cursor.trigger_cursor import TriggerCursorCommand
from commands.cursor.update_cursor import UpdateCursorCommand
from commands.help import HelpCommand
from commands.novel.create_novel import CreateNovelCommand
from commands.novel.list_novels import ListNovelsCommand
from commands.novel.novel import NovelCommand
from commands.pipeline.create_pipeline import CreatePipelineCommand
from commands.pipeline.list_pipelines import ListPipelinesCommand
from commands.pipeline.pipeline import PipelineCommand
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
    PipelineCommand(),
    CursorCommand(),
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
    "CreateCursorCommand",
    "CreateNovelCommand",
    "CreatePipelineCommand",
    "CreateRegexStageCommand",
    "CreateStageCommand",
    "CreateTTSEngineCommand",
    "CreateTTSStageCommand",
    "CursorCommand",
    "DeleteCursorCommand",
    "HelpCommand",
    "ListCursorsCommand",
    "ListNovelsCommand",
    "ListPipelinesCommand",
    "ListStagesCommand",
    "NovelCommand",
    "PipelineCommand",
    "SeekCursorCommand",
    "StageCommand",
    "TriggerCursorCommand",
    "UpdateCursorCommand",
    "pick_command",
]
