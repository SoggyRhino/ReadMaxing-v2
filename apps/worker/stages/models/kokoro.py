import ipaddress
import logging
import math
from pathlib import Path
import socket
from typing import Any
import urllib.parse
import urllib.request
from stages.models.model import TTSModel

logger = logging.getLogger(__name__)

DEFAULT_VOICE = "af_heart"
DEFAULT_SPEED = 1.0
DEFAULT_LANG = "en-us"
DEFAULT_PAUSE_MS = 200

KOKORO_RELEASE_BASE = (
    "https://github.com/thewh1teagle/kokoro-onnx/releases/download/model-files-v1.0"
)
KOKORO_DEFAULT_MODEL_URL = f"{KOKORO_RELEASE_BASE}/kokoro-v1.0.onnx"
KOKORO_DEFAULT_VOICES_URL = f"{KOKORO_RELEASE_BASE}/voices-v1.0.bin"

ALLOWED_DOWNLOAD_HOSTS: frozenset[str] = frozenset(
    {
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "huggingface.co",
        "cdn-lfs.huggingface.co",
        "cdn-lfs-us-1.huggingface.co",
    },
)


def _is_public_ip(addr: str) -> bool:
    ip = ipaddress.ip_address(addr)
    return not (
        ip.is_private
        or ip.is_loopback
        or ip.is_link_local
        or ip.is_multicast
        or ip.is_reserved
        or ip.is_unspecified
    )


def _validate_download_url(url: str) -> str:
    parsed = urllib.parse.urlparse(url.strip())
    if parsed.scheme.lower() != "https":
        raise ValueError(f"Only https:// URLs are allowed for Kokoro downloads, got '{url}'")
    hostname = (parsed.hostname or "").lower()
    if not hostname or hostname not in ALLOWED_DOWNLOAD_HOSTS:
        raise ValueError(
            f"Host '{hostname or '<empty>'}' is not in the Kokoro download allowlist",
        )
    try:
        infos = socket.getaddrinfo(hostname, parsed.port or 443, type=socket.SOCK_STREAM)
    except OSError:
        infos = []
    for info in infos:
        addr = info[4][0]
        if not _is_public_ip(addr):
            raise ValueError(
                f"Download host '{hostname}' resolved to disallowed IP address '{addr}'",
            )
    return url.strip()


class _SafeRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(  # type: ignore[override]
        self,
        req: urllib.request.Request,
        fp: Any,
        code: int,
        msg: str,
        headers: Any,
        newurl: str,
    ) -> urllib.request.Request | None:
        _validate_download_url(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _download_file(url: str, dest: Path) -> None:
    safe_url = _validate_download_url(url)
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    logger.info("Downloading %s -> %s", safe_url, dest)
    opener = urllib.request.build_opener(_SafeRedirectHandler())
    try:
        with opener.open(safe_url, timeout=300) as resp, open(tmp, "wb") as out:
            while True:
                buf = resp.read(1024 * 1024)
                if not buf:
                    break
                out.write(buf)
        tmp.replace(dest)
    except Exception:
        if tmp.exists():
            tmp.unlink(missing_ok=True)
        raise


def _resolve_contained_path(raw_path: str, models_dir: Path, label: str) -> Path:
    models_root = models_dir.resolve()
    candidate = Path(raw_path).expanduser()
    resolved = candidate.resolve() if candidate.is_absolute() else (models_root / candidate).resolve()
    if not resolved.is_relative_to(models_root):
        raise ValueError(
            f"Kokoro {label} path '{raw_path}' escapes models directory {models_root}",
        )
    return resolved


class KokoroModel(TTSModel):
    """Wrapper around kokoro-onnx that interprets Kokoro-specific tts_stages.config fields."""

    engine_id = "kokoro"

    def __init__(self, *, model_name: str = "kokoro-v1.0", models_dir: Path | None = None) -> None:
        super().__init__(model_name=model_name, models_dir=models_dir)
        self._kokoro: Any = None
        self._loaded_paths: tuple[Path, Path] | None = None

    def _resolve_model_paths(self, config: dict[str, Any]) -> tuple[Path, Path]:
        raw_model = config.get("model_path")
        if isinstance(raw_model, str) and raw_model.strip():
            model_path = _resolve_contained_path(raw_model.strip(), self.models_dir, "model_path")
        else:
            filename = (
                self.model_name
                if self.model_name.endswith(".onnx")
                else f"{self.model_name}.onnx"
            )
            model_path = _resolve_contained_path(filename, self.models_dir, "model_name")

        raw_voices = config.get("voices_path")
        if isinstance(raw_voices, str) and raw_voices.strip():
            voices_path = _resolve_contained_path(raw_voices.strip(), self.models_dir, "voices_path")
        else:
            primary = (self.models_dir / "voices-v1.0.bin").resolve()
            fallback = (self.models_dir / "voices.bin").resolve()
            voices_path = primary if primary.is_file() or not fallback.is_file() else fallback

        return model_path, voices_path

    def load_signature(self, config: dict[str, Any]) -> tuple[Any, ...]:
        return self._resolve_model_paths(config)

    def load(self, config: dict[str, Any]) -> None:
        model_path, voices_path = self._resolve_model_paths(config)
        if self._loaded and self._loaded_paths == (model_path, voices_path):
            return

        auto_download = bool(config.get("auto_download", False))
        if auto_download:
            if not model_path.is_file():
                _download_file(str(config.get("model_url") or KOKORO_DEFAULT_MODEL_URL), model_path)
            if not voices_path.is_file():
                _download_file(
                    str(config.get("voices_url") or KOKORO_DEFAULT_VOICES_URL),
                    voices_path,
                )

        if not model_path.is_file():
            raise FileNotFoundError(f"Kokoro ONNX model not found at {model_path}")
        if not voices_path.is_file():
            raise FileNotFoundError(f"Kokoro voices file not found at {voices_path}")

        try:
            from kokoro_onnx import Kokoro  # type: ignore[import-not-found]
        except ImportError as exc:
            raise RuntimeError(
                "kokoro-onnx is not installed. Install it on TTS worker nodes (`uv pip install kokoro-onnx`).",
            ) from exc

        logger.info("Loading Kokoro model=%s voices=%s", model_path, voices_path)
        self._kokoro = Kokoro(str(model_path), str(voices_path))
        self._loaded_paths = (model_path, voices_path)
        self._loaded = True

    def unload(self) -> None:
        if self._kokoro is not None:
            logger.info("Unloading Kokoro model '%s'", self.model_name)
        self._kokoro = None
        self._loaded_paths = None
        self._loaded = False

    def _prepare_synthesis(self, config: dict[str, Any]) -> dict[str, Any]:
        voice = str(config.get("voice") or DEFAULT_VOICE).strip()
        lang = str(config.get("lang") or DEFAULT_LANG).strip()
        raw_speed = config.get("speed", DEFAULT_SPEED)
        try:
            speed = float(raw_speed)
        except (TypeError, ValueError) as exc:
            raise ValueError(f"Invalid Kokoro speed '{raw_speed}'") from exc
        if not math.isfinite(speed) or speed <= 0.0 or speed > 4.0:
            raise ValueError(f"Kokoro speed must be a finite number in (0.0, 4.0], got {speed}")
        return {"voice": voice, "lang": lang, "speed": speed}

    def _synthesize_chunk(self, text: str, state: Any) -> tuple[Any, int]:
        samples, chunk_rate = self._kokoro.create(
            text,
            voice=state["voice"],
            speed=state["speed"],
            lang=state["lang"],
        )
        return samples, int(chunk_rate)
