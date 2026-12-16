from dataclasses import dataclass
from typing import Any
from client import WorkerClient
from stages import (
    ChapterContext,
    ModelManager,
    Stage,
    StageError,
    StageExecutionError,
    build_stage,
)


@dataclass(frozen=True)
class Pipeline:
    id: str
    name: str
    steps: tuple[Stage, ...]

    @classmethod
    def from_api(
        cls,
        data: dict[str, Any],
        *,
        client: WorkerClient | None = None,
        model_manager: ModelManager | None = None,
    ) -> "Pipeline":
        raw_steps = [s for s in (data.get("steps") or []) if isinstance(s, dict)]
        ordered_steps = sorted(raw_steps, key=lambda s: int(s.get("step_order") or 0))
        stages = tuple(
            build_stage(step, client=client, model_manager=model_manager)
            for step in ordered_steps
        )
        return cls(
            id=str(data.get("id") or ""),
            name=str(data.get("name") or "(unnamed)"),
            steps=stages,
        )

    def run(self, ctx: ChapterContext) -> ChapterContext:
        current = ctx
        for stage in self.steps:
            try:
                current = stage.run(current)
            except StageError:
                raise
            except Exception as exc:
                raise StageExecutionError(
                    f"Stage #{stage.step_order} ({stage.stage_type} '{stage.name}') failed: {exc}",
                    stage_type=stage.stage_type,
                    step_order=stage.step_order,
                    retryable=True,
                ) from exc
        return current
