set dotenv-load := true
set dotenv-filename := ".env.local"
set windows-shell := ["powershell.exe", "-NoLogo", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command"]

tf_dir := "infra/oracle"
gradlew := if os_family() == "windows" { "./gradlew.bat" } else { "./gradlew" }

# List available recipes
default:
    @just --list

# Initialize Oracle Terraform providers
tf-init:
    terraform -chdir={{tf_dir}} init

# Validate Oracle Terraform configuration
tf-validate:
    terraform -chdir={{tf_dir}} fmt -check -recursive
    terraform -chdir={{tf_dir}} validate

# Preview Oracle VM infrastructure changes
tf-plan:
    terraform -chdir={{tf_dir}} plan

# Provision/update Oracle VM infrastructure
tf-apply:
    terraform -chdir={{tf_dir}} apply

# Tear down Oracle VM infrastructure
tf-destroy:
    terraform -chdir={{tf_dir}} destroy

# Show Terraform outputs
tf-output:
    terraform -chdir={{tf_dir}} output

# Export Terraform outputs into infra/generated/ (oracle.json & oracle.env)
tf-env:
    python -c "import json, os, subprocess; os.makedirs('infra/generated', exist_ok=True); raw = subprocess.check_output(['terraform', '-chdir={{tf_dir}}', 'output', '-json'], text=True); data = json.loads(raw); open('infra/generated/oracle.json', 'w').write(json.dumps(data, indent=2) + '\n'); env_lines = [f'ORACLE_{k.upper()}={v[\"value\"]}' for k, v in data.items() if isinstance(v.get('value'), (str, int, float, bool))]; open('infra/generated/oracle.env', 'w').write('\n'.join(env_lines) + ('\n' if env_lines else '')); print('Wrote infra/generated/oracle.json and infra/generated/oracle.env')"

# SSH into the Oracle VM (uses ORACLE_SSH_HOST from .env.local if set, otherwise Terraform output)
ssh *args:
    python -c "import os, shlex, subprocess, sys; host = os.environ.get('ORACLE_SSH_HOST', '').strip(); user = os.environ.get('ORACLE_SSH_USER', '').strip() or 'ubuntu'; ip = host or subprocess.check_output(['terraform', '-chdir={{tf_dir}}', 'output', '-raw', 'public_ip'], text=True).strip(); extra = shlex.split(r'''{{args}}'''); sys.exit(print('No host found. Set ORACLE_SSH_HOST in .env.local or run just tf-apply first.') or 1) if not ip else sys.exit(subprocess.call(['ssh', f'{user}@{ip}', *extra]))"

# Copy apps/worker to the Oracle VM, install deps (ffmpeg, uv, TTS engines), and start systemd runner
ssh-setup-worker *args:
    python infra/oracle/deploy_worker.py {{args}}

# Show systemd status of the Oracle worker runner
ssh-worker-status:
    just ssh "sudo systemctl status readmaxing-worker --no-pager -l"

# Tail live systemd logs of the Oracle worker runner
ssh-worker-logs *args:
    just ssh "sudo journalctl -u readmaxing-worker -n 50 -f {{args}}"

# Check Wrangler authentication (uses .env.local CLOUDFLARE_API_TOKEN)
cf-whoami:
    wrangler whoami

# Run Cloudflare Workers locally (D1 + R2 + Queues emulated locally)
edge-dev:
    npm --prefix apps/edge run dev

# Run local Cloudflare Workers test suite (Vitest inside workerd)
edge-test:
    npm --prefix apps/edge test

# Generate Wrangler TypeScript binding types for all Workers
edge-types:
    npm --prefix apps/edge run typegen

# Typecheck Cloudflare Workers
edge-check:
    npm --prefix apps/edge run check

# Dry-run bundle & config check for all Cloudflare Workers
edge-dry-run:
    npm --prefix apps/edge run dry-run

# Deploy all Cloudflare Workers via Wrangler (uses .env.local CLOUDFLARE_API_TOKEN)
edge-deploy:
    npm --prefix apps/edge run deploy

# Deploy a single Cloudflare Worker (api | cron-feeder)
edge-deploy-one worker:
    npm --prefix apps/edge run deploy:{{worker}}

# Apply D1 migrations locally
edge-db-local:
    wrangler d1 migrations apply readmaxing-db --config apps/edge/wrangler.api.jsonc --local

# Apply D1 migrations to remote production database
edge-db-remote:
    wrangler d1 migrations apply readmaxing-db --config apps/edge/wrangler.api.jsonc --remote

# Run the Python CLI (preserves caller CWD)
cli *args:
    uv run --project apps/cli python apps/cli/cli.py {{args}}

# Mint a single-use pairing code and display a terminal QR code (e.g. just pair --role admin)
pair *args:
    uv run --project apps/cli python apps/cli/cli.py auth pair {{args}}

# Generate a 256-bit BOOTSTRAP_SECRET (32 random bytes, base64url)
gen-bootstrap:
    @python -c "import secrets; print('rm_boot_' + secrets.token_urlsafe(32))"

# Sync Python CLI virtual environment in apps/cli/.venv
cli-install:
    uv --directory apps/cli sync

# Run Python CLI unit tests
cli-test:
    uv --directory apps/cli run --extra dev pytest -v

# Run shared Python edge-client unit tests
edge-client-test:
    uv --directory packages/edge-client run --extra dev pytest -v

# Run the Python worker node
worker *args:
    uv --directory apps/worker run python main.py {{args}}

# Run Python worker unit tests
worker-test:
    uv --directory apps/worker run python -m unittest discover -s tests -v

# Build a naive multithreaded TTS throughput table (speed & hr/hr)
worker-bench *args:
    uv --directory apps/worker run python benchmark.py {{args}}

# Initialize Python worker virtual environment in apps/worker/.venv
worker-install:
    uv --directory apps/worker sync

# Run Kotlin EPUB library and CLI unit tests
epub-test:
    {{gradlew}} :packages:epub:test :tools:epub-cli:test

# Build and install the epub-cli distribution
epub-cli-build:
    {{gradlew}} :tools:epub-cli:installDist
