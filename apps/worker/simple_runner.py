from enum import Enum
import logging
import threading
from client import PulledMessage, WorkerApiError, WorkerClient
from pipeline import Pipeline
from stages import ChapterContext, ModelManager, StageError, StageRuntime

logger = logging.getLogger(__name__)


class RunOutcome(Enum):
    IDLE = "idle"
    COMPLETED = "completed"
    FAILED = "failed"


class SimpleRunner:
    """Basic single-threaded 1-at-a-time pipeline executor: pull -> run -> complete/fail."""

    def __init__(
        self,
        client: WorkerClient,
        *,
        model_manager: ModelManager | None = None,
        poll_interval_s: float = 5.0,
        max_poll_interval_s: float = 30.0,
        visibility_timeout_ms: int = 300_000,
        max_attempts: int = 3,
        retry_delay_s: int = 30,
    ) -> None:
        self.client = client
        self.model_manager = model_manager if model_manager is not None else ModelManager()
        self.poll_interval_s = poll_interval_s
        self.max_poll_interval_s = max_poll_interval_s
        self.visibility_timeout_ms = visibility_timeout_ms
        self.max_attempts = max_attempts
        self.retry_delay_s = retry_delay_s
        self._pipelines: dict[str, Pipeline] = {}

    def _get_pipeline(self, pipeline_id: str) -> Pipeline:
        cached = self._pipelines.get(pipeline_id)
        if cached is not None:
            return cached
        data = self.client.get_pipeline(pipeline_id)
        pipeline = Pipeline.from_api(data)
        self._pipelines[pipeline_id] = pipeline
        return pipeline

    def _process_message(self, msg: PulledMessage) -> RunOutcome:
        logger.info(
            "Processing novel=%s pipeline=%s chapter=%d (attempt=%d)",
            msg.novel_id,
            msg.pipeline_id,
            msg.chapter_number,
            msg.attempts,
        )
        try:
            pipeline = self._get_pipeline(msg.pipeline_id)
            chapter = self.client.get_chapter(msg.novel_id, msg.chapter_number)
            ctx = ChapterContext(
                novel_id=msg.novel_id,
                pipeline_id=msg.pipeline_id,
                chapter_number=msg.chapter_number,
                chapter_title=chapter.get("chapter_title"),
                text=str(chapter.get("raw_content") or ""),
            )
            ctx = pipeline.run(
                ctx,
                StageRuntime(client=self.client, model_manager=self.model_manager),
            )

            audio_id: str | None = None
            if ctx.audio is not None:
                uploaded = self.client.upload_chapter_audio(
                    novel_id=msg.novel_id,
                    chapter_number=msg.chapter_number,
                    pipeline_id=msg.pipeline_id,
                    tts_stage_id=ctx.audio.tts_stage_id,
                    audio_bytes=ctx.audio.data,
                    content_type=ctx.audio.content_type,
                    sha256_hex=ctx.audio.sha256_hex,
                )
                audio_id = str(uploaded["id"])

            result = self.client.complete(
                lease_id=msg.lease_id,
                novel_id=msg.novel_id,
                pipeline_id=msg.pipeline_id,
                chapter_number=msg.chapter_number,
                audio_id=audio_id,
            )
            feed = result.get("feed") if isinstance(result, dict) else None
            dispatched = len(feed.get("dispatched") or []) if isinstance(feed, dict) else 0
            logger.info(
                "Completed novel=%s pipeline=%s chapter=%d (output_chars=%d, audio_id=%s, feeder_dispatched=%d)",
                msg.novel_id,
                msg.pipeline_id,
                msg.chapter_number,
                len(ctx.text),
                audio_id,
                dispatched,
            )
            return RunOutcome.COMPLETED
        except WorkerApiError as exc:
            if exc.is_auth_error:
                logger.error(
                    "Fatal auth error (%s) on novel=%s pipeline=%s chapter=%d: %s",
                    exc.status_code,
                    msg.novel_id,
                    msg.pipeline_id,
                    msg.chapter_number,
                    exc,
                )
                raise
            permanent = exc.is_permanent_client_error or (msg.attempts >= self.max_attempts)
            logger.warning(
                "Edge API error on novel=%s pipeline=%s chapter=%d (status=%s attempt=%d permanent=%s): %s",
                msg.novel_id,
                msg.pipeline_id,
                msg.chapter_number,
                exc.status_code,
                msg.attempts,
                permanent,
                exc,
            )
            self._report_failure(
                msg,
                error_message=str(exc),
                permanent=permanent,
            )
            return RunOutcome.FAILED
        except StageError as exc:
            permanent = (not exc.retryable) or (msg.attempts >= self.max_attempts)
            logger.warning(
                "Stage error on novel=%s pipeline=%s chapter=%d (stage=%s step=%s attempt=%d permanent=%s): %s",
                msg.novel_id,
                msg.pipeline_id,
                msg.chapter_number,
                exc.stage_type,
                exc.step_order,
                msg.attempts,
                permanent,
                exc,
            )
            self._report_failure(
                msg,
                error_message=str(exc),
                failed_stage_type=exc.stage_type,
                failed_step_order=exc.step_order,
                permanent=permanent,
            )
            return RunOutcome.FAILED
        except Exception as exc:
            permanent = msg.attempts >= self.max_attempts
            logger.exception(
                "Unexpected error on novel=%s pipeline=%s chapter=%d (attempt=%d permanent=%s)",
                msg.novel_id,
                msg.pipeline_id,
                msg.chapter_number,
                msg.attempts,
                permanent,
            )
            self._report_failure(
                msg,
                error_message=str(exc) or type(exc).__name__,
                permanent=permanent,
            )
            return RunOutcome.FAILED

    def _report_failure(
        self,
        msg: PulledMessage,
        *,
        error_message: str,
        failed_stage_type: str | None = None,
        failed_step_order: int | None = None,
        permanent: bool = False,
    ) -> None:
        try:
            self.client.fail(
                lease_id=msg.lease_id,
                novel_id=msg.novel_id,
                pipeline_id=msg.pipeline_id,
                chapter_number=msg.chapter_number,
                error_message=error_message,
                failed_stage_type=failed_stage_type,
                failed_step_order=failed_step_order,
                attempts=msg.attempts,
                permanent=permanent,
                retry_delay_seconds=self.retry_delay_s,
            )
        except WorkerApiError as exc:
            if exc.is_auth_error:
                raise
            logger.exception(
                "Failed to report error for novel=%s pipeline=%s chapter=%d; lease will expire naturally",
                msg.novel_id,
                msg.pipeline_id,
                msg.chapter_number,
            )

    def run_once(self) -> RunOutcome:
        messages = self.client.pull(
            batch_size=1,
            visibility_timeout_ms=self.visibility_timeout_ms,
        )
        if not messages:
            return RunOutcome.IDLE
        outcome = RunOutcome.COMPLETED
        for msg in messages:
            if self._process_message(msg) is RunOutcome.FAILED:
                outcome = RunOutcome.FAILED
        return outcome

    def run_forever(self, stop_event: threading.Event | None = None) -> None:
        backoff = self.poll_interval_s
        try:
            while stop_event is None or not stop_event.is_set():
                try:
                    outcome = self.run_once()
                    if outcome is RunOutcome.COMPLETED:
                        backoff = self.poll_interval_s
                        continue
                    if outcome is RunOutcome.IDLE:
                        logger.debug("Queue empty; sleeping %.1fs", backoff)
                    else:
                        logger.info("Chapter failed; backing off for %.1fs", backoff)
                except WorkerApiError as exc:
                    if exc.is_auth_error:
                        logger.error("Fatal authentication error (%s); stopping worker: %s", exc.status_code, exc)
                        raise
                    logger.error(
                        "Edge API error during pull: %s; retrying in %.1fs",
                        exc,
                        backoff,
                    )
                except Exception:
                    logger.exception("Unhandled error in runner loop; retrying in %.1fs", backoff)

                if stop_event is not None:
                    stop_event.wait(backoff)
                else:
                    threading.Event().wait(backoff)
                backoff = min(backoff * 2, self.max_poll_interval_s)
        finally:
            self.model_manager.unload_all()
