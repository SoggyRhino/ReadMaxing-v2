import json
import sys
from typing import Annotated

import questionary
import segno
import typer

from api.auth import check_health, mint_pairing_code, redeem_pairing_code
from api.client import ValidationError
from context import get_context
from ui.formatters import format_utc_timestamp
from ui.prompts import prompt_optional_text, prompt_select, prompt_text

app = typer.Typer(help="Edge worker health and device pairing/authentication.", no_args_is_help=True)


def _supports_utf8_stdout() -> bool:
    if hasattr(sys.stdout, "reconfigure"):
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except Exception:
            pass
    encoding = (sys.stdout.encoding or "").lower()
    return "utf" in encoding


def render_terminal_qr(payload: str, *, use_ansi: bool | None = None) -> str:
    qr = segno.make(payload, error="m")
    matrix = [list(row) for row in qr.matrix_iter(scale=1, border=2)]

    if not _supports_utf8_stdout():
        return "\n".join("".join("##" if cell else "  " for cell in row) for row in matrix)

    ansi = sys.stdout.isatty() if use_ansi is None else use_ansi
    lines: list[str] = []
    width = len(matrix[0]) if matrix else 0

    for y in range(0, len(matrix), 2):
        top_row = matrix[y]
        bottom_row = matrix[y + 1] if y + 1 < len(matrix) else [0] * width
        chars: list[str] = []
        for top, bottom in zip(top_row, bottom_row):
            if ansi:
                if top and bottom:
                    chars.append("\u2588")
                elif top and not bottom:
                    chars.append("\u2580")
                elif not top and bottom:
                    chars.append("\u2584")
                else:
                    chars.append(" ")
            else:
                if not top and not bottom:
                    chars.append("\u2588")
                elif not top and bottom:
                    chars.append("\u2580")
                elif top and not bottom:
                    chars.append("\u2584")
                else:
                    chars.append(" ")
        line = "".join(chars)
        lines.append(f"\x1b[30;47m{line}\x1b[0m" if ansi else line)

    return "\n".join(lines)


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
    if state.as_json:
        state.print_json(data)
        return
    if short:
        print(code)
        return

    qr_payload = json.dumps(
        {"url": worker_url, "code": code, "role": data.get("role", resolved_role)},
        separators=(",", ":"),
    )
    print()
    print(render_terminal_qr(qr_payload))
    print()
    state.console.print(f"[bold]URL[/bold]     : {worker_url}")
    state.console.print(f"[bold]Role[/bold]    : {data.get('role', resolved_role)}")
    if data.get("label"):
        state.console.print(f"[bold]Label[/bold]   : {data['label']}")
    state.console.print(f"[bold]Code[/bold]    : [cyan]{code}[/cyan]")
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
