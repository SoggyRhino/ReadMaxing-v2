import os
from pathlib import Path
from dotenv import dotenv_values, set_key

DEFAULT_ENV_FILENAME = ".env.local"


def find_env_file(
    filename: str = DEFAULT_ENV_FILENAME,
    *,
    start_dir: Path | None = None,
) -> Path | None:
    """Walk upward from start_dir (or CWD) looking for an existing dotenv file."""
    base = (start_dir or Path.cwd()).resolve()
    for candidate in (base, *base.parents):
        env_path = candidate / filename
        if env_path.is_file():
            return env_path
    return None


def get_env_value(
    key: str,
    *,
    env_file: Path | None = None,
    start_dir: Path | None = None,
    filename: str = DEFAULT_ENV_FILENAME,
) -> str:
    """Resolve a setting from os.environ first, falling back to .env.local."""
    value = os.environ.get(key, "").strip()
    if value:
        return value

    path = env_file if env_file is not None else find_env_file(filename, start_dir=start_dir)
    if path is None or not path.is_file():
        return ""

    values = dotenv_values(path)
    raw = values.get(key)
    return raw.strip() if isinstance(raw, str) else ""


def set_env_value(
    key: str,
    value: str,
    *,
    env_file: Path | None = None,
    start_dir: Path | None = None,
    filename: str = DEFAULT_ENV_FILENAME,
) -> Path:
    """Set or update a key in .env.local, creating the file if it does not exist."""
    if env_file is not None:
        target = env_file
    else:
        found = find_env_file(filename, start_dir=start_dir)
        target = found if found is not None else (start_dir or Path.cwd()).resolve() / filename

    target.parent.mkdir(parents=True, exist_ok=True)
    if not target.exists():
        fd = os.open(str(target), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        os.close(fd)

    set_key(str(target), key, value, quote_mode="auto")
    try:
        os.chmod(target, 0o600)
    except OSError:
        pass
    return target
