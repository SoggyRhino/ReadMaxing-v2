import typer

from context import get_context

app = typer.Typer(help="AI provider utilities and stage execution.", no_args_is_help=True)


@app.command("add-key")
def add_key_cmd(ctx: typer.Context) -> None:
    """Placeholder for adding AI provider keys."""
    state = get_context(ctx)
    state.console.print("TODO: add provider key via Cloudflare AI Gateway / Secrets Store.")
