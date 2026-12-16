import argparse
import io
import os
from pathlib import Path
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

ENGINE_PACKAGES: dict[str, list[str]] = {
    "phonon": ["ptts"],
    "kokoro": ["kokoro-onnx"],
    "zonos3": ["torch", "transformers", "safetensors", "huggingface-hub", "accelerate"],
}

EXCLUDE_DIR_NAMES = {".venv", "__pycache__", ".pytest_cache", ".mypy_cache", ".ruff_cache"}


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
        ["cf", "pair", "--role", "worker", "--label", device_name, "--url", worker_url, "--short"],
    )
    redeem_args = [
        "cf",
        "redeem",
        "--name",
        device_name,
        "--code",
        code,
        "--url",
        worker_url,
        "--short",
    ]
    if not save_local:
        redeem_args.append("--no-save")
    return _run_cli_short(redeem_args)


def _build_remote_env_file(
    *,
    worker_url: str,
    worker_token: str,
    hf_token: str,
    models_dir: str,
) -> bytes:
    lines = [
        f"WORKER_URL={worker_url}",
        f"WORKER_TOKEN={worker_token}",
        f"READMAXING_MODELS_DIR={models_dir}",
    ]
    if hf_token:
        lines.append(f"HF_TOKEN={hf_token}")
    return ("\n".join(lines) + "\n").encode("utf-8")


def _build_remote_setup_script(
    *,
    user: str,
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
    quoted_pkgs = " ".join(shlex.quote(p) for p in packages)

    install_pkgs_line = (
        f'"$UV_BIN" pip install --python "{remote_dir}/.venv" {quoted_pkgs}'
        if packages
        else "true"
    )
    test_line = (
        'echo "Skipping remote unit tests (--skip-tests)"'
        if skip_tests
        else f'"{remote_dir}/.venv/bin/python" -m unittest discover -s "{remote_dir}/tests" -v'
    )
    service_action = (
        f"sudo systemctl enable {quoted_service} && sudo systemctl stop {quoted_service} || true"
        if no_start
        else f"sudo systemctl enable {quoted_service} && sudo systemctl restart {quoted_service} && sudo systemctl status {quoted_service} --no-pager -l"
    )

    return f"""set -euo pipefail
export PATH="$HOME/.local/bin:$HOME/.cargo/bin:$PATH"

echo "[1/5] Ensuring system packages (ffmpeg, curl)..."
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

echo "[2/5] Ensuring uv is installed..."
if ! command -v uv >/dev/null 2>&1; then
  curl -LsSf https://astral.sh/uv/install.sh | sh
  export PATH="$HOME/.local/bin:$PATH"
fi
UV_BIN="$(command -v uv)"

echo "[3/5] Setting up Python 3.12 venv and installing dependencies..."
mkdir -p {quoted_dir}/models
"$UV_BIN" venv --python 3.12 {quoted_dir}/.venv --allow-existing
"$UV_BIN" pip install --python {quoted_dir}/.venv -r {quoted_dir}/requirements.txt
{install_pkgs_line}

echo "[4/5] Verifying worker unit tests..."
cd {quoted_dir}
{test_line}

echo "[5/5] Installing systemd service ({service_name})..."
sudo tee /etc/systemd/system/{service_name}.service >/dev/null <<'EOF'
[Unit]
Description=ReadMaxing Worker Node
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User={user}
WorkingDirectory={remote_dir}
EnvironmentFile=/etc/{service_name}.env
ExecStart=/bin/bash -c 'exec {remote_dir}/.venv/bin/python {remote_dir}/main.py --models-dir {remote_dir}/models --poll-interval {poll_interval} --visibility-timeout {visibility_timeout}'
Restart=always
RestartSec=5
StandardOutput=journal
StandardError=journal

[Install]
WantedBy=multi-user.target
EOF

sudo systemctl daemon-reload
{service_action}
"""


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="just ssh-setup-worker",
        description="Copy apps/worker to the Oracle VM, install dependencies, and start the systemd runner.",
    )
    parser.add_argument("--host", help="Oracle VM IP/hostname (defaults to ORACLE_SSH_HOST or Terraform public_ip).")
    parser.add_argument("--user", help="SSH username (defaults to ORACLE_SSH_USER or 'ubuntu').")
    parser.add_argument("--key", help="Optional SSH private key path (defaults to ORACLE_SSH_KEY if set).")
    parser.add_argument(
        "--remote-dir",
        default="",
        help="Remote install directory (defaults to /home/<user>/readmaxing-worker).",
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
        help="Explicit paired WORKER token (defaults to WORKER_TOKEN if rm_live_*, otherwise auto-pairs & redeems).",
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
        "--no-save-local",
        action="store_true",
        help="When auto-pairing/redeeming, do not overwrite WORKER_TOKEN in local .env.local.",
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
        packages = _resolve_engine_packages(args.engines)
    except ValueError as exc:
        print(str(exc), file=sys.stderr)
        return 2

    user = _resolve_setting(args.user, "ORACLE_SSH_USER", "ubuntu")
    key_path = _resolve_setting(args.key, "ORACLE_SSH_KEY")
    worker_url = _resolve_setting(args.worker_url, "WORKER_URL")
    explicit_token = (args.token or "").strip()
    env_worker_token = _resolve_setting(None, "WORKER_TOKEN")
    hf_token = _resolve_setting(args.hf_token, "HF_TOKEN")
    remote_dir = args.remote_dir.strip() or f"/home/{user}/readmaxing-worker"

    if not worker_url:
        print("WORKER_URL is required (set in .env.local or pass --worker-url).", file=sys.stderr)
        return 1

    try:
        host = _resolve_host(args.host)
    except RuntimeError as exc:
        print(str(exc), file=sys.stderr)
        return 1

    device_name = args.device_name.strip() or f"oracle-{host}"
    needs_pair = args.pair or (
        not explicit_token and not env_worker_token.startswith(LIVE_TOKEN_PREFIX)
    )
    worker_token = explicit_token or ("" if needs_pair else env_worker_token)

    tarball = _build_worker_tarball(WORKER_DIR)

    if args.dry_run:
        token_desc = (
            f"(will pair & redeem as '{device_name}')"
            if needs_pair
            else f"(set, {len(worker_token)} chars)"
        )
        print(f"Target      : {user}@{host}:{remote_dir}")
        print(f"Service     : {args.service_name}.service")
        print(f"Worker URL  : {worker_url}")
        print(f"Worker Token: {token_desc}")
        print(f"HF Token    : {'(set)' if hf_token else '(not set)'}")
        print(f"Packages    : {', '.join(packages) if packages else '(stdlib only)'}")
        print(f"Tarball     : {len(tarball)} bytes")
        return 0

    if needs_pair:
        print(f"Minting and redeeming WORKER token for '{device_name}'...")
        try:
            worker_token = _pair_and_redeem_worker_token(
                worker_url=worker_url,
                device_name=device_name,
                save_local=not args.no_save_local,
            )
        except RuntimeError as exc:
            print(str(exc), file=sys.stderr)
            return 1
        print(f"Issued WORKER token for '{device_name}'.")

    ssh_base = _ssh_base_cmd(user, host, key_path)

    print(f"Deploying worker ({len(tarball)} bytes) to {user}@{host}:{remote_dir}...")
    quoted_dir = shlex.quote(remote_dir)
    _run_ssh(
        ssh_base,
        f"mkdir -p {quoted_dir} && tar -xzf - -C {quoted_dir}",
        stdin_bytes=tarball,
    )

    env_path = f"/etc/{args.service_name}.env"
    print(f"Writing {env_path} (chmod 600)...")
    env_bytes = _build_remote_env_file(
        worker_url=worker_url,
        worker_token=worker_token,
        hf_token=hf_token,
        models_dir=f"{remote_dir}/models",
    )
    quoted_env_path = shlex.quote(env_path)
    _run_ssh(
        ssh_base,
        (
            f"sudo tee {quoted_env_path} >/dev/null && "
            f"sudo chmod 600 {quoted_env_path} && "
            f"sudo chown root:root {quoted_env_path} && "
            f"rm -f {quoted_dir}/.env"
        ),
        stdin_bytes=env_bytes,
    )

    print("Running remote setup & starting systemd service...")
    setup_script = _build_remote_setup_script(
        user=user,
        remote_dir=remote_dir,
        service_name=args.service_name,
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
