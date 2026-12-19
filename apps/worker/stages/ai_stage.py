import logging
from typing import Any
from client import WorkerApiError
from stages.stage import ChapterContext, Stage, StageError, StageRuntime

logger = logging.getLogger(__name__)


class AIStage(Stage):
    def __init__(
        self,
        *,
        stage_id: str,
        name: str,
        step_order: int,
        provider: str,
        model_name: str,
    ) -> None:
        super().__init__(
            stage_type="AI",
            stage_id=stage_id,
            name=name,
            step_order=step_order,
        )
        self.provider = provider
        self.model_name = model_name

    @classmethod
    def from_step(cls, step: dict[str, Any]) -> "AIStage":
        config = step.get("config") if isinstance(step.get("config"), dict) else {}
        return cls(
            stage_id=str(step.get("stage_id") or ""),
            name=str(step.get("stage_name") or "(unnamed)"),
            step_order=int(step.get("step_order") or 1),
            provider=str(config.get("provider") or ""),
            model_name=str(config.get("model_name") or ""),
        )

    def run(self, ctx: ChapterContext, runtime: StageRuntime | None = None) -> ChapterContext:
        client = runtime.client if runtime is not None else None
        if client is None:
            raise StageError(
                "AI stage requires a WorkerClient in StageRuntime",
                stage_type="AI",
                step_order=self.step_order,
                retryable=False,
            )

        try:
            result = client.run_ai_stage(
                ai_stage_id=self.stage_id,
                novel_id=ctx.novel_id,
                text=ctx.text,
                chapter_title=ctx.chapter_title,
            )
        except WorkerApiError as exc:
            if exc.is_auth_error:
                raise
            retryable = exc.status_code is None or exc.status_code == 429 or exc.status_code >= 500
            raise StageError(
                f"AI stage '{self.name}' request failed: {exc}",
                stage_type="AI",
                step_order=self.step_order,
                retryable=retryable,
            ) from exc

        output_text = result.get("text")
        if not isinstance(output_text, str) or not output_text.strip():
            raise StageError(
                f"AI stage '{self.name}' returned empty output",
                stage_type="AI",
                step_order=self.step_order,
                retryable=True,
            )

        logger.info(
            "AI stage '%s' (%s/%s) finished chapter=%d (cached=%s, input_chars=%d, output_chars=%d)",
            self.name,
            result.get("provider") or self.provider,
            result.get("model") or self.model_name,
            ctx.chapter_number,
            bool(result.get("cached")),
            len(ctx.text),
            len(output_text),
        )
        ctx.text = output_text
        return ctx
