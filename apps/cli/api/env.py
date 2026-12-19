from pathlib import Path

from edge_client import find_env_file, get_env_value as _get_env_value, set_env_value as _set_env_value

REPO_ROOT = Path(__file__).resolve().parents[3]
ENV_FILE = REPO_ROOT / ".env.local"


def get_env_value(key: str) -> str:
    env_file = find_env_file() or ENV_FILE
    return _get_env_value(key, env_file=env_file)


def set_env_value(key: str, value: str) -> Path:
    env_file = find_env_file() or ENV_FILE
    return _set_env_value(key, value, env_file=env_file)


__all__ = ["ENV_FILE", "REPO_ROOT", "get_env_value", "set_env_value"]
