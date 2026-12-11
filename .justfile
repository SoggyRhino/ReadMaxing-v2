set dotenv-load := true
set dotenv-filename := ".env.local"
set windows-shell := ["powershell.exe", "-NoLogo", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command"]

tf_dir := "infra/oracle"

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

# Check Wrangler authentication (uses .env.local CLOUDFLARE_API_TOKEN)
cf-whoami:
    wrangler whoami

# Run Cloudflare Worker locally (D1 + R2 emulated locally)
edge-dev:
    npm --prefix apps/edge run dev

# Generate Wrangler TypeScript binding types from wrangler.toml
edge-types:
    npm --prefix apps/edge run typegen

# Typecheck Cloudflare Worker
edge-check:
    npm --prefix apps/edge run check

# Deploy Cloudflare Worker via Wrangler (uses .env.local CLOUDFLARE_API_TOKEN)
edge-deploy:
    npm --prefix apps/edge run deploy

# Apply D1 migrations locally
edge-db-local:
    wrangler d1 migrations apply readmaxing-db --config apps/edge/wrangler.toml --local

# Apply D1 migrations to remote production database
edge-db-remote:
    wrangler d1 migrations apply readmaxing-db --config apps/edge/wrangler.toml --remote

# Run the Python CLI
cli *args:
    uv --directory apps/cli run python cli.py {{args}}

# Install Python CLI dependencies into apps/cli/.venv
cli-install:
    uv venv apps/cli/.venv --allow-existing
    uv pip install -r apps/cli/requirements.txt --python apps/cli/.venv
