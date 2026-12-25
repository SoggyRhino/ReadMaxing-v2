"""SSH into the Oracle VM using ORACLE_SSH_HOST/USER/KEY or Terraform public_ip."""

import subprocess
import sys
from typing import Sequence

from deploy_worker import _resolve_host, _resolve_setting, _ssh_base_cmd


def build_ssh_command(extra_args: Sequence[str] = ()) -> list[str]:
    user = _resolve_setting(None, "ORACLE_SSH_USER", "ubuntu")
    key_path = _resolve_setting(None, "ORACLE_SSH_KEY")
    known_hosts = _resolve_setting(None, "ORACLE_SSH_KNOWN_HOSTS")
    batch_mode = _resolve_setting(None, "ORACLE_SSH_BATCH_MODE").lower() in ("1", "true", "yes")
    host = _resolve_host(None)
    return [
        *_ssh_base_cmd(user, host, key_path, batch_mode=batch_mode, known_hosts=known_hosts),
        *extra_args,
    ]


def main(argv: Sequence[str] | None = None) -> int:
    extra = list(sys.argv[1:] if argv is None else argv)
    try:
        cmd = build_ssh_command(extra)
    except RuntimeError as exc:
        print(str(exc), file=sys.stderr)
        return 1
    return subprocess.call(cmd)


if __name__ == "__main__":
    raise SystemExit(main())
