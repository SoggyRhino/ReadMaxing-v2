from abc import ABC, abstractmethod
import array
import io
import os
from pathlib import Path
import re
import shutil
import subprocess
from typing import Any, Sequence
import wave

AUDIO_CONTENT_TYPES: dict[str, str] = {
    "opus": "audio/ogg; codecs=opus",
    "ogg": "audio/ogg",
    "mp3": "audio/mpeg",
    "wav": "audio/wav",
    "flac": "audio/flac",
    "m4a": "audio/mp4",
    "aac": "audio/aac",
}

DEFAULT_MAX_CHUNK_CHARS = 450
DEFAULT_PAUSE_MS = 200
FFMPEG_TIMEOUT_S = 120.0
OPUS_SUPPORTED_SAMPLE_RATES = (8000, 12000, 16000, 24000, 48000)

_SENTENCE_SPLIT_RE = re.compile(r"(?<=[.!?])\s+")


def content_type_for_format(audio_format: str) -> str:
    return AUDIO_CONTENT_TYPES.get(audio_format.strip().lower(), "application/octet-stream")


def _discover_models_dir() -> Path:
    seen: set[Path] = set()
    repo_marker_root: Path | None = None
    for base in (Path.cwd(), Path(__file__).resolve().parent):
        resolved_base = base.resolve()
        for candidate in (resolved_base, *resolved_base.parents):
            if candidate in seen:
                continue
            seen.add(candidate)
            models_dir = candidate / "models"
            if models_dir.is_dir():
                return models_dir
            if repo_marker_root is None and (
                (candidate / ".git").exists() or (candidate / ".justfile").is_file()
            ):
                repo_marker_root = candidate
    if repo_marker_root is not None:
        return repo_marker_root / "models"
    return Path.cwd().resolve() / "models"


def resolve_models_dir(explicit: Path | None = None) -> Path:
    if explicit is not None:
        return explicit.expanduser().resolve()
    env_dir = os.environ.get("READMAXING_MODELS_DIR", "").strip()
    if env_dir:
        return Path(env_dir).expanduser().resolve()
    return _discover_models_dir()


def chunk_text(text: str, *, max_chars: int = DEFAULT_MAX_CHUNK_CHARS) -> list[str]:
    """Split chapter text into chunks respecting paragraph and sentence boundaries."""
    chunks: list[str] = []
    paragraphs = [p.strip() for p in re.split(r"\n\s*\n+", text) if p.strip()]
    for para in paragraphs:
        if len(para) <= max_chars:
            chunks.append(para)
            continue

        sentences = [s.strip() for s in _SENTENCE_SPLIT_RE.split(para) if s.strip()]
        buf = ""
        for sentence in sentences:
            if len(sentence) > max_chars:
                if buf:
                    chunks.append(buf)
                    buf = ""
                words = sentence.split()
                word_buf = ""
                for word in words:
                    candidate = f"{word_buf} {word}".strip() if word_buf else word
                    if len(candidate) <= max_chars:
                        word_buf = candidate
                    else:
                        if word_buf:
                            chunks.append(word_buf)
                        word_buf = word
                if word_buf:
                    chunks.append(word_buf)
                continue

            candidate = f"{buf} {sentence}".strip() if buf else sentence
            if len(candidate) <= max_chars:
                buf = candidate
            else:
                if buf:
                    chunks.append(buf)
                buf = sentence
        if buf:
            chunks.append(buf)
    return chunks


def float32_to_pcm16_bytes(samples: Sequence[float]) -> bytes:
    """Convert mono float32 samples in [-1.0, 1.0] into little-endian signed 16-bit PCM bytes."""
    tobytes = getattr(samples, "tobytes", None)
    dtype = getattr(samples, "dtype", None)
    if callable(tobytes) and dtype is not None:
        try:
            import numpy as np  # type: ignore[import-not-found]

            arr = np.asarray(samples, dtype=np.float32).reshape(-1)
            clipped = np.clip(arr, -1.0, 1.0)
            pcm16 = (clipped * 32767.0).astype("<i2")
            return pcm16.tobytes()
        except Exception:
            pass

    pcm = array.array("h")
    for s in samples:
        clamped = -1.0 if s < -1.0 else (1.0 if s > 1.0 else float(s))
        pcm.append(int(clamped * 32767.0))
    if array.array("h", [1]).tobytes() != b"\x01\x00":
        pcm.byteswap()
    return pcm.tobytes()


def _resolve_opus_sample_rate(sample_rate_hz: int) -> int:
    if sample_rate_hz in OPUS_SUPPORTED_SAMPLE_RATES:
        return sample_rate_hz
    if sample_rate_hz > 24000:
        return 48000
    return min(OPUS_SUPPORTED_SAMPLE_RATES, key=lambda r: abs(r - sample_rate_hz))


def encode_pcm16(
    pcm16_bytes: bytes,
    source_sample_rate_hz: int,
    *,
    audio_format: str,
    sample_rate_hz: int | None,
    bitrate_kbps: int,
    timeout: float = FFMPEG_TIMEOUT_S,
) -> bytes:
    """Encode mono s16le PCM bytes into the requested target audio format."""
    if not pcm16_bytes:
        raise ValueError("Cannot encode empty PCM audio")

    fmt = audio_format.strip().lower()
    target_rate = sample_rate_hz if sample_rate_hz is not None else source_sample_rate_hz
    if fmt in ("opus", "ogg"):
        target_rate = _resolve_opus_sample_rate(target_rate)

    if fmt == "wav" and target_rate == source_sample_rate_hz:
        buf = io.BytesIO()
        with wave.open(buf, "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(source_sample_rate_hz)
            wf.writeframes(pcm16_bytes)
        return buf.getvalue()

    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError(
            f"ffmpeg is required to encode '{fmt}' audio at {target_rate}Hz (not found on PATH)",
        )

    cmd = [
        ffmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-f",
        "s16le",
        "-ar",
        str(source_sample_rate_hz),
        "-ac",
        "1",
        "-i",
        "pipe:0",
    ]
    if target_rate != source_sample_rate_hz:
        cmd.extend(["-ar", str(target_rate)])

    if fmt in ("opus", "ogg"):
        cmd.extend(["-c:a", "libopus", "-b:a", f"{bitrate_kbps}k", "-f", "ogg", "pipe:1"])
    elif fmt == "mp3":
        cmd.extend(["-c:a", "libmp3lame", "-b:a", f"{bitrate_kbps}k", "-f", "mp3", "pipe:1"])
    elif fmt == "flac":
        cmd.extend(["-c:a", "flac", "-f", "flac", "pipe:1"])
    elif fmt == "m4a":
        cmd.extend([
            "-c:a", "aac",
            "-b:a", f"{bitrate_kbps}k",
            "-movflags", "+frag_keyframe+empty_moov",
            "-f", "mp4",
            "pipe:1",
        ])
    elif fmt == "aac":
        cmd.extend(["-c:a", "aac", "-b:a", f"{bitrate_kbps}k", "-f", "adts", "pipe:1"])
    elif fmt == "wav":
        cmd.extend(["-c:a", "pcm_s16le", "-f", "wav", "pipe:1"])
    else:
        raise ValueError(f"Unsupported audio format '{audio_format}'")

    try:
        proc = subprocess.run(
            cmd,
            input=pcm16_bytes,
            capture_output=True,
            check=False,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError(f"ffmpeg timed out encoding '{fmt}' after {timeout}s") from exc

    if proc.returncode != 0 or not proc.stdout:
        stderr = proc.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"ffmpeg failed encoding '{fmt}': {stderr or f'exit {proc.returncode}'}")
    return proc.stdout


class TTSModel(ABC):
    """Base wrapper for a local TTS engine. Converts text -> encoded audio bytes."""

    engine_id: str = ""

    def __init__(self, *, model_name: str, models_dir: Path | None = None) -> None:
        self.model_name = model_name
        self.models_dir = resolve_models_dir(models_dir)
        self._loaded = False

    @property
    def is_loaded(self) -> bool:
        return self._loaded

    def load_signature(self, config: dict[str, Any]) -> tuple[Any, ...]:
        """Return a hashable key representing config fields that require reloading weights."""
        return ()

    @abstractmethod
    def load(self, config: dict[str, Any]) -> None:
        """Load model weights into memory."""
        raise NotImplementedError

    @abstractmethod
    def unload(self) -> None:
        """Release model weights from memory."""
        raise NotImplementedError

    def _prepare_synthesis(self, config: dict[str, Any]) -> Any:
        return config

    def _synthesize_chunk(self, text: str, state: Any) -> tuple[Any, int]:
        raise NotImplementedError

    def synthesize(
        self,
        text: str,
        *,
        sample_rate_hz: int | None,
        bitrate_kbps: int,
        audio_format: str,
        config: dict[str, Any],
    ) -> bytes:
        """Synthesize text into encoded audio bytes according to engine-specific config."""
        if not self._loaded:
            self.load(config)

        state = self._prepare_synthesis(config)
        max_chunk_chars = int(config.get("max_chunk_chars", DEFAULT_MAX_CHUNK_CHARS))
        pause_ms = max(0, int(config.get("pause_ms", DEFAULT_PAUSE_MS)))
        chunks = chunk_text(text, max_chars=max(50, max_chunk_chars))
        if not chunks:
            raise ValueError("Cannot synthesize empty chapter text")

        pcm_parts: list[bytes] = []
        source_rate: int | None = None

        for idx, chunk in enumerate(chunks):
            samples, chunk_rate = self._synthesize_chunk(chunk, state)
            chunk_rate_int = int(chunk_rate)
            if source_rate is None:
                source_rate = chunk_rate_int
            pcm_parts.append(float32_to_pcm16_bytes(samples))
            if pause_ms > 0 and idx < len(chunks) - 1:
                silence_samples = int(source_rate * (pause_ms / 1000.0))
                pcm_parts.append(b"\x00\x00" * silence_samples)

        if source_rate is None:
            raise ValueError("Cannot synthesize empty chapter text")
        return encode_pcm16(
            b"".join(pcm_parts),
            source_rate,
            audio_format=audio_format,
            sample_rate_hz=sample_rate_hz,
            bitrate_kbps=bitrate_kbps,
        )
