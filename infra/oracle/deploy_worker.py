import argparse
from datetime import datetime, timezone
import io
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tarfile
from typing import Sequence

REPO_ROOT = Path(__file__).resolve().parents[2]
TF_DIR = REPO_ROOT / "infra" / "oracle"
CLI_DIR = REPO_ROOT / "apps" / "cli"
WORKER_DIR = REPO_ROOT / "apps" / "worker"
EDGE_CLIENT_DIR = REPO_ROOT / "packages" / "edge-client"
ENV_LOCAL_PATH = REPO_ROOT / ".env.local"
LIVE_TOKEN_PREFIX = "rm_live_"
WORKER_SYSTEM_USER = "readmaxing"
WORKER_STATE_DIR = "/var/lib/readmaxing"
DEFAULT_REMOTE_DIR = "/opt/readmaxing-worker"
RELEASES_TO_KEEP = 3
SERVICE_NAME_REGEX = re.compile(r"^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")
REMOTE_DIR_REGEX = re.compile(r"^/[a-zA-Z0-9][a-zA-Z0-9._/-]{0,127}$")
UV_VERSION = "0.13.5"
UV_SHA256 = {
    "x86_64": "f68d291c75783122dad58ab77def0e13f3233f358731db5d6d7e8715603b928f",
    "aarch64": "4bb69cf95ed13f23713bb7bc09f241896ea0c75b7c557e615a20604b82f9c403",
}

ENGINE_PACKAGES: dict[str, list[str]] = {
    "phonon": ["ptts"],
    "kokoro": ["kokoro-onnx"],
    "zonos3": ["torch", "transformers", "safetensors", "huggingface-hub", "accelerate"],
}

EXCLUDE_DIR_NAMES = {".venv", "__pycache__", ".pytest_cache", ".mypy_cache", ".ruff_cache"}


def _validate_service_name(service_name: str) -> str:
    cleaned = service_name.strip()
    if not SERVICE_NAME_REGEX.fullmatch(cleaned):
        raise ValueError(
            f"Invalid --service-name '{service_name}': must match {SERVICE_NAME_REGEX.pattern}",
        )
    return cleaned


def _validate_remote_dir(remote_dir: str) -> str:
    cleaned = remote_dir.strip().rstrip("/")
    if not cleaned or not REMOTE_DIR_REGEX.fullmatch(cleaned):
        raise ValueError(
            f"Invalid --remote-dir '{remote_dir}': must match {REMOTE_DIR_REGEX.pattern}",
        )
    if ".." in cleaned.split("/"):
        raise ValueError(f"Invalid --remote-dir '{remote_dir}': '..' segments are not allowed")
    return cleaned


def _read_dotenv_value(path: Path, key: str) -> str:
    if not path.is_file():
        return ""
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        if k.strip() == key:
            return v.strip().strip('"').strip("'")
    return ""


def _resolve_setting(cli_value: str | None, env_key: str, default: str = "") -> str:
    if cli_value and cli_value.strip():
        return cli_value.strip()
    env_val = os.environ.get(env_key, "").strip()
    if env_val:
        return env_val
    return _read_dotenv_value(ENV_LOCAL_PATH, env_key) or default


def _resolve_host(cli_host: str | None) -> str:
    host = _resolve_setting(cli_host, "ORACLE_SSH_HOST")
    if host:
        return host
    try:
        ip = subprocess.check_output(
            ["terraform", f"-chdir={TF_DIR}", "output", "-raw", "public_ip"],
            text=True,
            stderr=subprocess.DEVNULL,
        ).strip()
        if ip:
            return ip
    except Exception:
        pass
    raise RuntimeError(
        "No Oracle host found. Set ORACLE_SSH_HOST in .env.local, pass --host, or run `just tf-apply` first.",
    )


def _ssh_base_cmd(
    user: str,
    host: str,
    key_path: str,
    *,
    batch_mode: bool = False,
    known_hosts: str = "",
    strict_host_key_checking: str | None = None,
) -> list[str]:
    batch_val = "yes" if batch_mode else "no"
    if strict_host_key_checking:
        strict_val = strict_host_key_checking
    elif known_hosts:
        strict_val = "yes"
    else:
        strict_val = "accept-new"
    cmd = ["ssh", "-o", f"BatchMode={batch_val}", "-o", f"StrictHostKeyChecking={strict_val}"]
    if known_hosts:
        cmd.extend(["-o", f"UserKnownHostsFile={known_hosts}"])
    if key_path:
        cmd.extend(["-i", key_path])
    cmd.append(f"{user}@{host}")
    return cmd


def _run_ssh(
    ssh_base: list[str],
    remote_cmd: str,
    *,
    stdin_bytes: bytes | None = None,
    check: bool = True,
) -> subprocess.CompletedProcess[bytes]:
    proc = subprocess.run([*ssh_base, remote_cmd], input=stdin_bytes, check=False)
    if check and proc.returncode != 0:
        raise RuntimeError(f"Remote SSH command failed (exit {proc.returncode})")
    return proc


def _remote_has_worker_token(ssh_base: list[str], env_path: str) -> bool:
    quoted_env_path = shlex.quote(env_path)
    proc = _run_ssh(
        ssh_base,
        f"sudo test -f {quoted_env_path} && sudo grep -q '^WORKER_TOKEN={LIVE_TOKEN_PREFIX}' {quoted_env_path}",
        check=False,
    )
    return proc.returncode == 0


def _add_dir_to_tar(tar: tarfile.TarFile, source_dir: Path, prefix: str = "") -> None:
    for path in sorted(source_dir.rglob("*")):
        rel = path.relative_to(source_dir)
        if any(part in EXCLUDE_DIR_NAMES for part in rel.parts) or path.suffix in (".pyc", ".pyo"):
            continue
        if path.is_file():
            arcname = f"{prefix}/{rel.as_posix()}" if prefix else rel.as_posix()
            tar.add(path, arcname=arcname)


def _build_worker_tarball(worker_dir: Path, edge_client_dir: Path | None = None) -> bytes:
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as tar:
        _add_dir_to_tar(tar, worker_dir)
        if edge_client_dir is not None and edge_client_dir.is_dir():
            _add_dir_to_tar(tar, edge_client_dir, prefix="vendor/edge-client")
    return buf.getvalue()


def _resolve_engine_packages(raw_engines: str) -> list[str]:
    tokens = [e.strip().lower() for e in raw_engines.split(",") if e.strip()]
    if not tokens or tokens == ["none"]:
        return []
    if "all" in tokens:
        tokens = list(ENGINE_PACKAGES.keys())
    packages: list[str] = []
    for engine in tokens:
        pkgs = ENGINE_PACKAGES.get(engine)
        if pkgs is None:
            valid = ", ".join((*ENGINE_PACKAGES.keys(), "all", "none"))
            raise ValueError(f"Unknown engine '{engine}' (valid: {valid})")
        for pkg in pkgs:
            if pkg not in packages:
                packages.append(pkg)
    return packages


def _run_cli_short(cli_args: list[str]) -> str:
    proc = subprocess.run(
        ["uv", "--directory", str(CLI_DIR), "run", "python", "cli.py", *cli_args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=False,
    )
    if proc.returncode != 0:
        detail = proc.stderr.strip() or proc.stdout.strip() or f"exit {proc.returncode}"
        raise RuntimeError(f"CLI command failed (`{' '.join(cli_args)}`): {detail}")
    value = proc.stdout.strip().splitlines()[-1].strip() if proc.stdout.strip() else ""
    if not value:
        raise RuntimeError(f"CLI command returned empty output (`{' '.join(cli_args)}`)")
    return value


def _pair_and_redeem_worker_token(*, worker_url: str, device_name: str, save_local: bool) -> str:
    code = _run_cli_short(
        ["--url", worker_url, "auth", "pair", "--role", "worker", "--label", device_name, "--short"],
    )
    redeem_args = ["--url", worker_url, "auth", "redeem", "--name", device_name, "--code", code, "--short"]
    if not save_local:
        redeem_args.append("--no-save")
    return _run_cli_short(redeem_args)


def _build_remote_env_file(
    *,
    worker_url: str,
    worker_token: str | None,
    hf_token: str,
    models_dir: str,
) -> bytes:
    lines = [f"WORKER_URL={worker_url}", f"READMAXING_MODELS_DIR={models_dir}"]
    if worker_token:
        lines.append(f"WORKER_TOKEN={worker_token}")
    if hf_token:
        lines.append(f"HF_TOKEN={hf_token}")
    return ("\n".join(lines) + "\n").encode("utf-8")


def _build_atomic_env_write_cmd(
    *,
    env_path: str,
    remote_dir: str,
    preserve_existing_token: bool,
    target_path: str | None = None,
) -> str:
    quoted_env = shlex.quote(env_path)
    dest_path = target_path or env_path
    quoted_dest = shlex.quote(dest_path)
    quoted_tmp = shlex.quote(f"{dest_path}.tmp")
    quoted_dir = shlex.quote(remote_dir)
    preserve_line = (
        f" && sudo grep '^WORKER_TOKEN=' {quoted_env} | sudo tee -a {quoted_tmp} >/dev/null"
        if preserve_existing_token
        else ""
    )
    return (
        f"umask 077 && "
        f"sudo install -m 600 -o root -g root /dev/null {quoted_tmp} && "
        f"sudo tee {quoted_tmp} >/dev/null"
        f"{preserve_line} && "
        f"sudo mv -f {quoted_tmp} {quoted_dest} && "
        f"sudo rm -f {quoted_dir}/.env"
    )


def _build_systemd_unit(
    *,
    remote_dir: str,
    service_name: str,
    poll_interval: float,
    visibility_timeout: int,
) -> str:
    remote_dir = _validate_remote_dir(remote_dir)
    service_name = _validate_service_name(service_name)
    current_dir = f"{remote_dir}/current"
    protect_home = "read-only" if remote_dir.startswith("/home/") else "true"
    return f"""[Unit]
Description=ReadMaxing Worker Node
After=network-online.target
Wants=network-online.target
StartLimitIntervalSec=300
StartLimitBurst=5

[Service]
Type=simple
User={WORKER_SYSTEM_USER}
Group={WORKER_SYSTEM_USER}
WorkingDirectory={current_dir}
Environment=HOME={WORKER_STATE_DIR}
EnvironmentFile=/etc/{service_name}.env
ExecStart={current_dir}/.venv/bin/python {current_dir}/main.py --models-dir {remote_dir}/models --poll-interval {poll_interval} --visibility-timeout {visibility_timeout}
Restart=always
RestartSec=5
TimeoutStopSec=600
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome={protect_home}
PrivateTmp=true
ReadWritePaths={remote_dir}/models {WORKER_STATE_DIR}
StandardOutput=journal
StandardError=journal

[Install]
WantedBy=multi-user.target
"""


def _build_remote_release_script(
    *,
    remote_dir: str,
    release_dir: str,
    service_name: str,
    packages: list[str],
    poll_interval: float,
    visibility_timeout: int,
    skip_tests: bool,
    no_start: bool,
    staged_env_path: str | None = None,
) -> str:
    remote_dir = _validate_remote_dir(remote_dir)
    service_name = _validate_service_name(service_name)
    quoted_dir = shlex.quote(remote_dir)
    quoted_release = shlex.quote(release_dir)
    quoted_current = shlex.quote(f"{remote_dir}/current")
    quoted_releases = shlex.quote(f"{remote_dir}/releases")
    quoted_state = shlex.quote(WORKER_STATE_DIR)
    quoted_service = shlex.quote(service_name)
    quoted_unit_path = shlex.quote(f"/etc/systemd/system/{service_name}.service")
    quoted_env_path = shlex.quote(f"/etc/{service_name}.env")
    quoted_staged_env = shlex.quote(staged_env_path) if staged_env_path else ""
    quoted_pkgs = " ".join(shlex.quote(p) for p in packages)

    install_targets = [f"{quoted_release}/vendor/edge-client"]
    if quoted_pkgs:
        install_targets.append(quoted_pkgs)
    install_pkgs_line = (
        f'"$UV_BIN" pip install --python {quoted_release}/.venv {" ".join(install_targets)}'
    )
    test_line = (
        'echo "Skipping remote unit tests (--skip-tests)"'
        if skip_tests
        else f"sudo -u {WORKER_SYSTEM_USER} {quoted_release}/.venv/bin/python -m unittest discover -s {quoted_release}/tests -v"
    )
    env_swap_line = (
        f"if sudo test -f {quoted_staged_env}; then sudo mv -f {quoted_staged_env} {quoted_env_path}; fi"
        if staged_env_path
        else "true"
    )
    if no_start:
        service_action = (
            f"sudo systemctl enable {quoted_service} && sudo systemctl stop {quoted_service} || true"
        )
    else:
        service_action = f"""if ! (sudo systemctl enable {quoted_service} && sudo systemctl restart {quoted_service} && sudo systemctl is-active --quiet {quoted_service}); then
  echo "ERROR: {service_name} failed to start; rolling back to previous release..." >&2
  if [ -n "$PREV_RELEASE" ]; then
    sudo ln -sfn "$PREV_RELEASE" {quoted_current}
  fi
  if [ -n "$PREV_UNIT_BACKUP" ] && sudo test -f "$PREV_UNIT_BACKUP"; then
    sudo cp -a "$PREV_UNIT_BACKUP" {quoted_unit_path}
  fi
  if [ -n "$PREV_ENV_BACKUP" ] && sudo test -f "$PREV_ENV_BACKUP"; then
    sudo cp -a "$PREV_ENV_BACKUP" {quoted_env_path}
  fi
  sudo systemctl daemon-reload
  if [ -n "$PREV_RELEASE" ]; then
    sudo systemctl restart {quoted_service} || true
  fi
  sudo rm -rf "$BACKUP_DIR"
  exit 1
fi
sudo systemctl status {quoted_service} --no-pager -l"""
    unit_content = _build_systemd_unit(
        remote_dir=remote_dir,
        service_name=service_name,
        poll_interval=poll_interval,
        visibility_timeout=visibility_timeout,
    )

    return f"""set -euo pipefail
export PATH="/usr/local/bin:$HOME/.local/bin:$PATH"

echo "[1/5] Ensuring Ubuntu prerequisites (readmaxing user, ffmpeg, pinned uv)..."
if ! id -u {WORKER_SYSTEM_USER} >/dev/null 2>&1; then
  sudo useradd --system --home-dir {quoted_state} --create-home --shell /usr/sbin/nologin {WORKER_SYSTEM_USER}
fi
sudo mkdir -p {quoted_state} {quoted_dir}/models {quoted_releases}
if ! command -v ffmpeg >/dev/null 2>&1; then
  sudo apt-get update -y && sudo apt-get install -y ffmpeg
fi
if ! command -v uv >/dev/null 2>&1; then
  UV_VERSION="{UV_VERSION}"
  case "$(uname -m)" in
    x86_64)
      UV_ARCH="x86_64-unknown-linux-gnu"
      UV_SHA256="{UV_SHA256['x86_64']}"
      ;;
    aarch64|arm64)
      UV_ARCH="aarch64-unknown-linux-gnu"
      UV_SHA256="{UV_SHA256['aarch64']}"
      ;;
    *)
      echo "Unsupported architecture for uv: $(uname -m)" >&2
      exit 1
      ;;
  esac
  TMP_UV_DIR="$(mktemp -d)"
  curl -fsSL -o "$TMP_UV_DIR/uv.tar.gz" "https://github.com/astral-sh/uv/releases/download/${{UV_VERSION}}/uv-${{UV_ARCH}}.tar.gz"
  echo "${{UV_SHA256}}  $TMP_UV_DIR/uv.tar.gz" | sha256sum -c -
  tar -xzf "$TMP_UV_DIR/uv.tar.gz" -C "$TMP_UV_DIR"
  sudo install -m 755 "$TMP_UV_DIR/uv-${{UV_ARCH}}/uv" /usr/local/bin/uv
  sudo install -m 755 "$TMP_UV_DIR/uv-${{UV_ARCH}}/uvx" /usr/local/bin/uvx
  rm -rf "$TMP_UV_DIR"
fi
UV_BIN="$(command -v uv)"

echo "[2/5] Building venv in staged release ({release_dir})..."
"$UV_BIN" venv --python 3.12 {quoted_release}/.venv
{install_pkgs_line}
sudo chown -R root:{WORKER_SYSTEM_USER} {quoted_release}
sudo chmod -R g+rX,o-w {quoted_release}
sudo chown -R {WORKER_SYSTEM_USER}:{WORKER_SYSTEM_USER} {quoted_dir}/models {quoted_state}

echo "[3/5] Verifying staged release unit tests..."
cd {quoted_release}
{test_line}

echo "[4/5] Activating release symlink, env, and systemd unit ({service_name})..."
BACKUP_DIR="$(mktemp -d)"
PREV_RELEASE=""
PREV_UNIT_BACKUP=""
PREV_ENV_BACKUP=""
if [ -L {quoted_current} ]; then
  PREV_RELEASE="$(readlink -f {quoted_current} || true)"
fi
if sudo test -f {quoted_unit_path}; then
  PREV_UNIT_BACKUP="$BACKUP_DIR/prev.service"
  sudo cp -a {quoted_unit_path} "$PREV_UNIT_BACKUP"
fi
if sudo test -f {quoted_env_path}; then
  PREV_ENV_BACKUP="$BACKUP_DIR/prev.env"
  sudo cp -a {quoted_env_path} "$PREV_ENV_BACKUP"
fi
{env_swap_line}
sudo tee {quoted_unit_path} >/dev/null <<'EOF'
{unit_content}EOF
sudo ln -sfn {quoted_release} {quoted_current}
sudo systemctl daemon-reload
{service_action}
sudo rm -rf "$BACKUP_DIR"

echo "[5/5] Pruning old releases (keeping latest {RELEASES_TO_KEEP})..."
idx=0
while IFS= read -r -d '' entry; do
  rel_path="${{entry#* }}"
  idx=$((idx + 1))
  if [ "$idx" -gt {RELEASES_TO_KEEP} ]; then
    sudo rm -rf "$rel_path"
  fi
done < <(find {quoted_releases} -mindepth 1 -maxdepth 1 -type d -printf '%T@ %p\\0' | sort -zrn)
"""


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just ssh-setup-worker",
        description="Atomically deploy apps/worker to the Oracle VM and restart the hardened systemd runner.",
    )
    parser.add_argument("--host", help="Oracle VM IP/hostname (defaults to ORACLE_SSH_HOST or Terraform public_ip).")
    parser.add_argument("--user", help="SSH username (defaults to ORACLE_SSH_USER or 'ubuntu').")
    parser.add_argument("--key", help="Optional SSH private key path (defaults to ORACLE_SSH_KEY if set).")
    parser.add_argument("--known-hosts", help="Optional SSH known_hosts file (defaults to ORACLE_SSH_KNOWN_HOSTS if set).")
    parser.add_argument("--batch-mode", action="store_true", help="Enable SSH BatchMode=yes for non-interactive deploys.")
    parser.add_argument("--remote-dir", default=DEFAULT_REMOTE_DIR, help=f"Remote root dir (default: {DEFAULT_REMOTE_DIR}).")
    parser.add_argument("--service-name", default="readmaxing-worker", help="systemd service name.")
    parser.add_argument("--engines", default="phonon,kokoro", help="Comma-separated TTS engines: phonon, kokoro, zonos3, all, none.")
    parser.add_argument("--worker-url", help="Edge API URL (defaults to WORKER_URL env / .env.local).")
    parser.add_argument("--token", help="Explicit paired WORKER token (otherwise preserves remote token or pairs fresh).")
    parser.add_argument("--pair", action="store_true", help="Force minting & redeeming a fresh paired WORKER token.")
    parser.add_argument("--device-name", default="", help="Device name when pairing (defaults to oracle-<host>).")
    parser.add_argument("--save-local", action="store_true", help="Also write newly paired token to local .env.local.")
    parser.add_argument("--hf-token", help="Optional Hugging Face token (defaults to HF_TOKEN env / .env.local).")
    parser.add_argument("--poll-interval", type=float, default=5.0, help="Runner base poll interval in seconds.")
    parser.add_argument("--visibility-timeout", type=int, default=300, help="Queue lease visibility timeout in seconds.")
    parser.add_argument("--skip-tests", action="store_true", help="Skip running worker unit tests on the VM.")
    parser.add_argument("--no-start", action="store_true", help="Install/configure the service without starting it.")
    parser.add_argument("--dry-run", action="store_true", help="Print resolved target & config without connecting.")
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    args = _build_parser().parse_args(argv)
    try:
        service_name = _validate_service_name(args.service_name)
        remote_dir = _validate_remote_dir(args.remote_dir or DEFAULT_REMOTE_DIR)
        packages = _resolve_engine_packages(args.engines)
    except ValueError as exc:
        print(str(exc), file=sys.stderr)
        return 2

    user = _resolve_setting(args.user, "ORACLE_SSH_USER", "ubuntu")
    key_path = _resolve_setting(args.key, "ORACLE_SSH_KEY")
    known_hosts = _resolve_setting(args.known_hosts, "ORACLE_SSH_KNOWN_HOSTS")
    batch_mode = bool(args.batch_mode or _resolve_setting(None, "ORACLE_SSH_BATCH_MODE").lower() in ("1", "true", "yes"))
    worker_url = _resolve_setting(args.worker_url, "WORKER_URL")
    explicit_token = (args.token or "").strip()
    hf_token = _resolve_setting(args.hf_token, "HF_TOKEN")

    if not worker_url:
        print("WORKER_URL is required (set in .env.local or pass --worker-url).", file=sys.stderr)
        return 1

    try:
        host = _resolve_host(args.host)
    except RuntimeError as exc:
        print(str(exc), file=sys.stderr)
        return 1

    device_name = args.device_name.strip() or f"oracle-{host}"
    release_id = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    release_dir = f"{remote_dir}/releases/{release_id}"
    tarball = _build_worker_tarball(WORKER_DIR, EDGE_CLIENT_DIR)

    if args.dry_run:
        if explicit_token:
            token_desc = f"(explicit --token, {len(explicit_token)} chars)"
        elif args.pair:
            token_desc = f"(will pair & redeem fresh token as '{device_name}')"
        else:
            token_desc = f"(reuse existing remote /etc/{service_name}.env token, or pair fresh as '{device_name}')"
        print(f"Target      : {user}@{host}:{release_dir} -> {remote_dir}/current")
        print(f"Service     : {service_name}.service (User={WORKER_SYSTEM_USER})")
        print(f"Worker URL  : {worker_url}")
        print(f"Worker Token: {token_desc}")
        print(f"HF Token    : {'(set)' if hf_token else '(not set)'}")
        print(f"Packages    : {', '.join(packages) if packages else '(stdlib only)'}")
        print(f"Tarball     : {len(tarball)} bytes")
        return 0

    ssh_base = _ssh_base_cmd(user, host, key_path, batch_mode=batch_mode, known_hosts=known_hosts)
    env_path = f"/etc/{service_name}.env"
    staged_env_path = f"{env_path}.staged"

    preserve_existing_token = False
    worker_token: str | None = explicit_token or None
    if not worker_token:
        if not args.pair and _remote_has_worker_token(ssh_base, env_path):
            preserve_existing_token = True
            print(f"Preserving existing WORKER_TOKEN in {env_path} on {host}.")
        else:
            print(f"Minting and redeeming fresh WORKER token for '{device_name}'...")
            try:
                worker_token = _pair_and_redeem_worker_token(
                    worker_url=worker_url,
                    device_name=device_name,
                    save_local=args.save_local,
                )
            except RuntimeError as exc:
                print(str(exc), file=sys.stderr)
                return 1
            print(f"Issued WORKER token for '{device_name}'.")

    print(f"Staging worker ({len(tarball)} bytes) to {user}@{host}:{release_dir}...")
    quoted_release = shlex.quote(release_dir)
    _run_ssh(
        ssh_base,
        f"sudo mkdir -p {quoted_release} && sudo chown {shlex.quote(user)}:{shlex.quote(user)} {quoted_release} && tar -xzf - -C {quoted_release}",
        stdin_bytes=tarball,
    )

    print(f"Staging {staged_env_path} atomically (0600 root:root)...")
    env_bytes = _build_remote_env_file(
        worker_url=worker_url,
        worker_token=worker_token,
        hf_token=hf_token,
        models_dir=f"{remote_dir}/models",
    )
    _run_ssh(
        ssh_base,
        _build_atomic_env_write_cmd(
            env_path=env_path,
            remote_dir=remote_dir,
            preserve_existing_token=preserve_existing_token,
            target_path=staged_env_path,
        ),
        stdin_bytes=env_bytes,
    )

    print("Running atomic release activation...")
    script = _build_remote_release_script(
        remote_dir=remote_dir,
        release_dir=release_dir,
        service_name=service_name,
        packages=packages,
        poll_interval=args.poll_interval,
        visibility_timeout=args.visibility_timeout,
        skip_tests=args.skip_tests,
        no_start=args.no_start,
        staged_env_path=staged_env_path,
    )
    _run_ssh(ssh_base, "bash -s", stdin_bytes=script.encode("utf-8"))
    print(f"Worker deployed and running on {user}@{host}. View logs with: just ssh-worker-logs")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
