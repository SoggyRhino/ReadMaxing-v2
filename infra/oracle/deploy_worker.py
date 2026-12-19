import argparse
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
ENV_LOCAL_PATH = REPO_ROOT / ".env.local"
LIVE_TOKEN_PREFIX = "rm_live_"
WORKER_SYSTEM_USER = "readmaxing"
WORKER_STATE_DIR = "/var/lib/readmaxing"
DEFAULT_REMOTE_DIR = "/opt/readmaxing-worker"
SERVICE_NAME_REGEX = re.compile(r"^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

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
    dotenv_val = _read_dotenv_value(ENV_LOCAL_PATH, env_key)
    return dotenv_val or default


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


def _ssh_base_cmd(user: str, host: str, key_path: str) -> list[str]:
    cmd = ["ssh", "-o", "BatchMode=no", "-o", "StrictHostKeyChecking=accept-new"]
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
    proc = subprocess.run(
        [*ssh_base, remote_cmd],
        input=stdin_bytes,
        check=False,
    )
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


def _build_worker_tarball(worker_dir: Path) -> bytes:
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as tar:
        for path in sorted(worker_dir.rglob("*")):
            rel = path.relative_to(worker_dir)
            if any(part in EXCLUDE_DIR_NAMES for part in rel.parts):
                continue
            if path.suffix in (".pyc", ".pyo"):
                continue
            if path.is_file():
                tar.add(path, arcname=rel.as_posix())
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


def _pair_and_redeem_worker_token(
    *,
    worker_url: str,
    device_name: str,
    save_local: bool,
) -> str:
    code = _run_cli_short(
        ["--url", worker_url, "auth", "pair", "--role", "worker", "--label", device_name, "--short"],
    )
    redeem_args = [
        "--url",
        worker_url,
        "auth",
        "redeem",
        "--name",
        device_name,
        "--code",
        code,
        "--short",
    ]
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
    lines = [
        f"WORKER_URL={worker_url}",
        f"READMAXING_MODELS_DIR={models_dir}",
    ]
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
) -> str:
    quoted_env = shlex.quote(env_path)
    quoted_tmp = shlex.quote(f"{env_path}.tmp")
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
        f"sudo mv -f {quoted_tmp} {quoted_env} && "
        f"sudo rm -f {quoted_dir}/.env"
    )


def _build_systemd_unit(
    *,
    remote_dir: str,
    service_name: str,
    poll_interval: float,
    visibility_timeout: int,
) -> str:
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
WorkingDirectory={remote_dir}
Environment=HOME={WORKER_STATE_DIR}
EnvironmentFile=/etc/{service_name}.env
ExecStart={remote_dir}/.venv/bin/python {remote_dir}/main.py --models-dir {remote_dir}/models --poll-interval {poll_interval} --visibility-timeout {visibility_timeout}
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


def _build_remote_setup_script(
    *,
    remote_dir: str,
    service_name: str,
    packages: list[str],
    poll_interval: float,
    visibility_timeout: int,
    skip_tests: bool,
    no_start: bool,
) -> str:
    quoted_dir = shlex.quote(remote_dir)
    quoted_service = shlex.quote(service_name)
    quoted_state = shlex.quote(WORKER_STATE_DIR)
    quoted_pkgs = " ".join(shlex.quote(p) for p in packages)

    install_pkgs_line = (
        f'"$UV_BIN" pip install --python "{remote_dir}/.venv" {quoted_pkgs}'
        if packages
        else "true"
    )
    test_line = (
        'echo "Skipping remote unit tests (--skip-tests)"'
        if skip_tests
        else f'sudo -u {WORKER_SYSTEM_USER} "{remote_dir}/.venv/bin/python" -m unittest discover -s "{remote_dir}/tests" -v'
    )
    service_action = (
        f"sudo systemctl enable {quoted_service} && sudo systemctl stop {quoted_service} || true"
        if no_start
        else f"sudo systemctl enable {quoted_service} && sudo systemctl restart {quoted_service} && sudo systemctl status {quoted_service} --no-pager -l"
    )
    unit_content = _build_systemd_unit(
        remote_dir=remote_dir,
        service_name=service_name,
        poll_interval=poll_interval,
        visibility_timeout=visibility_timeout,
    )

    return f"""set -euo pipefail
export PATH="$HOME/.local/bin:$HOME/.cargo/bin:$PATH"

echo "[1/6] Ensuring dedicated system user ({WORKER_SYSTEM_USER}) and journald caps..."
if ! id -u {WORKER_SYSTEM_USER} >/dev/null 2>&1; then
  sudo useradd --system --home-dir {quoted_state} --create-home --shell /usr/sbin/nologin {WORKER_SYSTEM_USER}
fi
sudo mkdir -p {quoted_state} {quoted_dir}/models /etc/systemd/journald.conf.d
sudo tee /etc/systemd/journald.conf.d/readmaxing.conf >/dev/null <<'EOF'
[Journal]
SystemMaxUse=200M
MaxRetentionSec=14day
EOF
sudo systemctl restart systemd-journald || true

echo "[2/6] Ensuring system packages (ffmpeg, curl)..."
if ! command -v ffmpeg >/dev/null 2>&1; then
  if command -v apt-get >/dev/null 2>&1; then
    sudo apt-get update -y
    sudo apt-get install -y ffmpeg
  elif command -v dnf >/dev/null 2>&1; then
    sudo dnf install -y ffmpeg || echo "WARNING: 'dnf install ffmpeg' failed (may need RPM Fusion); WAV output still works without ffmpeg."
  elif command -v yum >/dev/null 2>&1; then
    sudo yum install -y ffmpeg || echo "WARNING: 'yum install ffmpeg' failed; WAV output still works without ffmpeg."
  else
    echo "WARNING: Could not auto-install ffmpeg; WAV output still works, install ffmpeg manually for Opus."
  fi
fi

echo "[3/6] Ensuring uv is installed..."
if ! command -v uv >/dev/null 2>&1; then
  curl -LsSf https://astral.sh/uv/install.sh | sh
  export PATH="$HOME/.local/bin:$PATH"
fi
UV_BIN="$(command -v uv)"

echo "[4/6] Setting up Python 3.12 venv and installing dependencies..."
"$UV_BIN" venv --python 3.12 {quoted_dir}/.venv --allow-existing
{install_pkgs_line}
sudo chown -R {WORKER_SYSTEM_USER}:{WORKER_SYSTEM_USER} {quoted_dir} {quoted_state}

echo "[5/6] Verifying worker unit tests..."
cd {quoted_dir}
{test_line}

echo "[6/6] Installing hardened systemd service ({service_name})..."
sudo tee /etc/systemd/system/{service_name}.service >/dev/null <<'EOF'
{unit_content}EOF

sudo systemctl daemon-reload
{service_action}
"""


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just ssh-setup-worker",
        description="Copy apps/worker to the Oracle VM, install dependencies, and start the hardened systemd runner.",
    )
    parser.add_argument("--host", help="Oracle VM IP/hostname (defaults to ORACLE_SSH_HOST or Terraform public_ip).")
    parser.add_argument("--user", help="SSH username (defaults to ORACLE_SSH_USER or 'ubuntu').")
    parser.add_argument("--key", help="Optional SSH private key path (defaults to ORACLE_SSH_KEY if set).")
    parser.add_argument(
        "--remote-dir",
        default=DEFAULT_REMOTE_DIR,
        help=f"Remote install directory (default: {DEFAULT_REMOTE_DIR}).",
    )
    parser.add_argument(
        "--service-name",
        default="readmaxing-worker",
        help="systemd service name (default: readmaxing-worker).",
    )
    parser.add_argument(
        "--engines",
        default="phonon,kokoro",
        help="Comma-separated TTS engines to install on the VM: phonon, kokoro, zonos3, all, none (default: phonon,kokoro).",
    )
    parser.add_argument("--worker-url", help="Edge API URL (defaults to WORKER_URL env / .env.local).")
    parser.add_argument(
        "--token",
        help="Explicit paired WORKER token (if omitted, preserves existing remote token or pairs a fresh per-VM token).",
    )
    parser.add_argument(
        "--pair",
        action="store_true",
        help="Force minting & redeeming a fresh paired WORKER token via the CLI.",
    )
    parser.add_argument(
        "--device-name",
        default="",
        help="Device name used when pairing/redeeming a worker token (defaults to oracle-<host>).",
    )
    parser.add_argument(
        "--save-local",
        action="store_true",
        help="When pairing/redeeming, also write WORKER_TOKEN to local .env.local (off by default to avoid cross-VM reuse).",
    )
    parser.add_argument("--hf-token", help="Optional Hugging Face token (defaults to HF_TOKEN env / .env.local).")
    parser.add_argument(
        "--poll-interval",
        type=float,
        default=5.0,
        help="Runner base poll interval in seconds (default: 5.0).",
    )
    parser.add_argument(
        "--visibility-timeout",
        type=int,
        default=300,
        help="Queue lease visibility timeout in seconds (default: 300).",
    )
    parser.add_argument("--skip-tests", action="store_true", help="Skip running worker unit tests on the VM.")
    parser.add_argument("--no-start", action="store_true", help="Install/configure the service without starting it.")
    parser.add_argument("--dry-run", action="store_true", help="Print resolved target & config without connecting.")
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)

    try:
        service_name = _validate_service_name(args.service_name)
        packages = _resolve_engine_packages(args.engines)
    except ValueError as exc:
        print(str(exc), file=sys.stderr)
        return 2

    user = _resolve_setting(args.user, "ORACLE_SSH_USER", "ubuntu")
    key_path = _resolve_setting(args.key, "ORACLE_SSH_KEY")
    worker_url = _resolve_setting(args.worker_url, "WORKER_URL")
    explicit_token = (args.token or "").strip()
    hf_token = _resolve_setting(args.hf_token, "HF_TOKEN")
    remote_dir = args.remote_dir.strip() or DEFAULT_REMOTE_DIR

    if not worker_url:
        print("WORKER_URL is required (set in .env.local or pass --worker-url).", file=sys.stderr)
        return 1

    try:
        host = _resolve_host(args.host)
    except RuntimeError as exc:
        print(str(exc), file=sys.stderr)
        return 1

    device_name = args.device_name.strip() or f"oracle-{host}"
    tarball = _build_worker_tarball(WORKER_DIR)

    if args.dry_run:
        if explicit_token:
            token_desc = f"(explicit --token, {len(explicit_token)} chars)"
        elif args.pair:
            token_desc = f"(will pair & redeem fresh token as '{device_name}')"
        else:
            token_desc = f"(reuse existing remote /etc/{service_name}.env token, or pair fresh as '{device_name}')"
        print(f"Target      : {user}@{host}:{remote_dir}")
        print(f"Service     : {service_name}.service (User={WORKER_SYSTEM_USER})")
        print(f"Worker URL  : {worker_url}")
        print(f"Worker Token: {token_desc}")
        print(f"HF Token    : {'(set)' if hf_token else '(not set)'}")
        print(f"Packages    : {', '.join(packages) if packages else '(stdlib only)'}")
        print(f"Tarball     : {len(tarball)} bytes")
        return 0

    ssh_base = _ssh_base_cmd(user, host, key_path)
    env_path = f"/etc/{service_name}.env"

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

    print(f"Deploying worker ({len(tarball)} bytes) to {user}@{host}:{remote_dir}...")
    quoted_dir = shlex.quote(remote_dir)
    _run_ssh(
        ssh_base,
        f"sudo mkdir -p {quoted_dir} && sudo chown {shlex.quote(user)}:{shlex.quote(user)} {quoted_dir} && tar -xzf - -C {quoted_dir}",
        stdin_bytes=tarball,
    )

    print(f"Writing {env_path} atomically (0600 root:root)...")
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
        ),
        stdin_bytes=env_bytes,
    )

    print("Running remote setup & starting hardened systemd service...")
    setup_script = _build_remote_setup_script(
        remote_dir=remote_dir,
        service_name=service_name,
        packages=packages,
        poll_interval=args.poll_interval,
        visibility_timeout=args.visibility_timeout,
        skip_tests=args.skip_tests,
        no_start=args.no_start,
    )
    _run_ssh(ssh_base, "bash -s", stdin_bytes=setup_script.encode("utf-8"))
    print(f"Worker deployed and running on {user}@{host}. View logs with: just ssh-worker-logs")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
