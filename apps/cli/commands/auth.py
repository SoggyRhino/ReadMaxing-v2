import io
import json
from typing import Annotated
import urllib.parse

import questionary
import segno
import typer

from api.auth import (
    check_health,
    get_me,
    list_tokens,
    mint_pairing_code,
    redeem_pairing_code,
    revoke_token,
)
from api.client import ValidationError
from context import get_context
from ui.formatters import format_utc_timestamp, print_summary, print_tokens_table
from ui.prompts import prompt_optional_text, prompt_select, prompt_text

app = typer.Typer(help="Edge worker health and device pairing/authentication.", no_args_is_help=True)


def build_pairing_deep_link(worker_url: str, code: str) -> str:
    clean_url = worker_url.strip().rstrip("/")
    query = urllib.parse.urlencode({"url": clean_url, "code": code.strip()})
    return f"readmaxing://pair?{query}"


def render_terminal_qr(payload: str) -> str:
    qr = segno.make(payload, error="m")
    buf = io.StringIO()
    qr.terminal(out=buf, compact=True, border=2)
    return buf.getvalue().rstrip("\n")


@app.command("health")
def health_cmd(ctx: typer.Context) -> None:
    """Check Edge API health."""
    state = get_context(ctx)
    with state.client(require_auth=False) as client:
        status, health_url, data = check_health(client)
    if state.as_json:
        state.print_json({"status": status, "url": health_url, "data": data})
    else:
        state.console.print(f"{status} {health_url} -> {json.dumps(data)}")
    if not (status == 200 and data.get("ok") is True):
        raise typer.Exit(code=1)


@app.command("pair")
def pair_cmd(
    ctx: typer.Context,
    role: Annotated[str | None, typer.Option("--role", "-r", help="Role for pairing code (admin | worker).")] = None,
    label: Annotated[str | None, typer.Option("--label", "-l", help="Optional label for the pairing code.")] = None,
    short: Annotated[bool, typer.Option("--short", "-s", help="Print only the raw pairing code.")] = False,
) -> None:
    """Mint a single-use pairing code and display a terminal QR code."""
    state = get_context(ctx)
    if role is None:
        role = state.require_interactive(
            lambda: prompt_select(
                "Pairing role:",
                [
                    questionary.Choice(title="admin (full API access)", value="ADMIN"),
                    questionary.Choice(title="worker (chapter processing node)", value="WORKER"),
                ],
            ),
            hint="Pass --role admin|worker.",
        )
    resolved_role = role.strip().upper()
    if resolved_role not in ("ADMIN", "WORKER"):
        raise ValidationError("Role must be 'admin' or 'worker'.")

    if label is None and not short and state.interactive:
        label = prompt_optional_text("Optional label (e.g. oracle-vm-1):")

    with state.client(require_auth=True, allow_bootstrap=True) as client:
        data = mint_pairing_code(client, role=resolved_role, label=label)
        worker_url = client.worker_url

    code = str(data.get("code") or "")
    deep_link = build_pairing_deep_link(worker_url, code)
    if state.as_json:
        state.print_json({**data, "deep_link": deep_link})
        return
    if short:
        print(code)
        return

    print()
    print(render_terminal_qr(deep_link))
    print()
    state.console.print(f"[bold]URL[/bold]     : {worker_url}")
    state.console.print(f"[bold]Role[/bold]    : {data.get('role', resolved_role)}")
    if data.get("label"):
        state.console.print(f"[bold]Label[/bold]   : {data['label']}")
    state.console.print(f"[bold]Code[/bold]    : [cyan]{code}[/cyan]")
    state.console.print(f"[bold]Link[/bold]    : {deep_link}")
    if data.get("expires_at"):
        state.console.print(f"[bold]Expires[/bold] : {format_utc_timestamp(data['expires_at'])}")
    print()


@app.command("redeem")
def redeem_cmd(
    ctx: typer.Context,
    name: Annotated[str | None, typer.Option("--name", "-n", help="Device name for the issued token.")] = None,
    code: Annotated[str | None, typer.Option("--code", "-c", help="Single-use pairing code.")] = None,
    short: Annotated[bool, typer.Option("--short", "-s", help="Print only the issued bearer token.")] = False,
    no_save: Annotated[bool, typer.Option("--no-save", help="Do not write the token to .env.local.")] = False,
) -> None:
    """Redeem a pairing code for a device bearer token."""
    state = get_context(ctx)
    device_name = name or state.require_interactive(
        lambda: prompt_text("Device name:", required=True, required_error="Device name is required."),
        hint="Pass --name <name>.",
    )
    pairing_code = code or state.require_interactive(
        lambda: prompt_text("Pairing code:", required=True, required_error="Pairing code is required."),
        hint="Pass --code <code>.",
    )

    with state.client(require_auth=False) as client:
        data, env_key, saved_path = redeem_pairing_code(
            client,
            code=pairing_code,
            device_name=device_name,
            save_to_env=not no_save,
        )

    if state.as_json:
        state.print_json(data)
        return
    if short:
        print(str(data.get("token", "")))
        return

    print()
    state.console.print(f"[bold]Name[/bold]  : {data.get('name', device_name.strip())}")
    state.console.print(f"[bold]Role[/bold]  : {data.get('role', '')}")
    state.console.print(f"[bold]ID[/bold]    : {data.get('id', '')}")
    state.console.print(f"[bold]Token[/bold] : [cyan]{data.get('token', '')}[/cyan]")
    if saved_path is not None:
        state.console.print(f"[green]Saved {env_key} to {saved_path}[/green]")
    print()


@app.command("tokens")
def tokens_cmd(
    ctx: typer.Context,
    page: Annotated[int, typer.Option(min=1, help="Page number.")] = 1,
    limit: Annotated[int, typer.Option(min=1, max=100, help="Items per page.")] = 20,
) -> None:
    """List issued auth tokens."""
    state = get_context(ctx)
    with state.client(require_auth=True, allow_bootstrap=True) as client:
        data = list_tokens(client, page=page, limit=limit)
    if state.as_json:
        state.print_json(data)
        return
    tokens = [t for t in (data.get("tokens") or []) if isinstance(t, dict)]
    if not tokens:
        state.console.print("No auth tokens found.")
        return
    print_tokens_table(tokens, console=state.console)


@app.command("revoke")
def revoke_cmd(
    ctx: typer.Context,
    token_id: Annotated[str, typer.Argument(help="Token ID to revoke.")],
) -> None:
    """Revoke an auth token by ID."""
    state = get_context(ctx)
    state.confirm(f"revoke token {token_id}", cancel_message="Revoke cancelled.")
    with state.client(require_auth=True, allow_bootstrap=True) as client:
        data = revoke_token(client, token_id)
    if state.as_json:
        state.print_json(data)
        return
    if data.get("already_revoked"):
        state.console.print(f"[yellow]Token already revoked:[/yellow] {data.get('name')} ({data.get('id')})")
    else:
        state.console.print(f"[green]Revoked token:[/green] {data.get('name')} ({data.get('id')})")


@app.command("me")
def me_cmd(ctx: typer.Context) -> None:
    """Show the currently authenticated identity."""
    state = get_context(ctx)
    with state.client(require_auth=True, allow_bootstrap=True) as client:
        data = get_me(client)
    if state.as_json:
        state.print_json(data)
        return
    print_summary(
        "Current Identity",
        [
            ("ID", str(data.get("id") or "(bootstrap)")),
            ("Name", str(data.get("name") or "")),
            ("Role", str(data.get("role") or "")),
            ("Bootstrap", "yes" if data.get("is_bootstrap") else "no"),
        ],
        console=state.console,
    )
