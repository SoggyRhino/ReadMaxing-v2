from dataclasses import dataclass
import time
from typing import Any, Callable
from stages import (
    ChapterContext,
    Stage,
    StageError,
    StageRuntime,
    build_stage,
)


@dataclass(frozen=True)
class Pipeline:
    id: str
    name: str
    steps: tuple[Stage, ...]

    @classmethod
    def from_api(cls, data: dict[str, Any]) -> "Pipeline":
        raw_steps = [s for s in (data.get("steps") or []) if isinstance(s, dict)]
        ordered_steps = sorted(raw_steps, key=lambda s: int(s.get("step_order") or 0))
        stages = tuple(build_stage(step) for step in ordered_steps)
        return cls(
            id=str(data.get("id") or ""),
            name=str(data.get("name") or "(unnamed)"),
            steps=stages,
        )

    def run(
        self,
        ctx: ChapterContext,
        runtime: StageRuntime | None = None,
        *,
        on_stage_start: Callable[[Stage], None] | None = None,
        on_stage_end: Callable[[Stage, int], None] | None = None,
    ) -> ChapterContext:
        current = ctx
        for stage in self.steps:
            if on_stage_start is not None:
                on_stage_start(stage)
            stage_start = time.monotonic()
            try:
                current = stage.run(current, runtime)
            except StageError:
                raise
            except Exception as exc:
                raise StageError(
                    f"Stage #{stage.step_order} ({stage.stage_type} '{stage.name}') failed: {exc}",
                    stage_type=stage.stage_type,
                    step_order=stage.step_order,
                    retryable=True,
                ) from exc
            finally:
                if on_stage_end is not None:
                    elapsed_ms = max(0, int(round((time.monotonic() - stage_start) * 1000)))
                    on_stage_end(stage, elapsed_ms)
        return current
