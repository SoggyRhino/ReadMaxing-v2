from abc import ABC, abstractmethod
from dataclasses import dataclass
from typing import Any


@dataclass(frozen=True)
class AudioArtifact:
    data: bytes
    audio_format: str
    content_type: str
    sha256_hex: str
    tts_stage_id: str


@dataclass
class ChapterContext:
    novel_id: str
    pipeline_id: str
    chapter_number: int
    chapter_title: str | None
    text: str
    audio: AudioArtifact | None = None


@dataclass(frozen=True)
class StageRuntime:
    client: Any = None
    model_manager: Any = None


class StageError(Exception):
    def __init__(
        self,
        message: str,
        *,
        stage_type: str | None = None,
        step_order: int | None = None,
        retryable: bool = True,
    ) -> None:
        super().__init__(message)
        self.stage_type = stage_type
        self.step_order = step_order
        self.retryable = retryable


class UnsupportedStageError(StageError):
    def __init__(self, stage_type: str, *, step_order: int | None = None) -> None:
        super().__init__(
            f"Stage type '{stage_type}' is not supported by this worker yet",
            stage_type=stage_type,
            step_order=step_order,
            retryable=True,
        )


class Stage(ABC):
    def __init__(
        self,
        *,
        stage_type: str,
        stage_id: str,
        name: str,
        step_order: int,
    ) -> None:
        self.stage_type = stage_type
        self.stage_id = stage_id
        self.name = name
        self.step_order = step_order

    @abstractmethod
    def run(self, ctx: ChapterContext, runtime: StageRuntime | None = None) -> ChapterContext:
        raise NotImplementedError
