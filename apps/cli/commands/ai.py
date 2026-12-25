from pathlib import Path
from typing import Annotated

import typer
from rich.table import Table

from api.ai import (
    add_ai_provider_model,
    clear_ai_cache,
    delete_ai_provider_model,
    generate_ai,
    list_ai_providers,
    patch_ai_provider,
    run_ai_stage,
)
from api.client import ValidationError
from context import get_context
from ui.formatters import print_summary

app = typer.Typer(help="Run AI generation, AI stages, and manage AI providers/cache.", no_args_is_help=True)
providers_app = typer.Typer(help="List and manage AI providers and suggested models.", no_args_is_help=True)
app.add_typer(providers_app, name="providers")


def _resolve_text_input(text: str | None, file: Path | None, *, flag_name: str) -> str:
    if text is not None and file is not None:
        raise ValidationError(f"Specify either {flag_name} or --file, not both.")
    if file is not None:
        resolved = file.expanduser().resolve()
        if not resolved.is_file():
            raise ValidationError(f"Input file not found: {resolved}")
        return resolved.read_text(encoding="utf-8")
    if text is not None:
        return text
    raise ValidationError(f"Provide {flag_name} or --file.")


@providers_app.command("list")
def providers_list_cmd(
    ctx: typer.Context,
    all_providers: Annotated[
        bool,
        typer.Option("--all", help="Include disabled providers (requires ADMIN token)."),
    ] = False,
) -> None:
    """List available AI providers and their catalog models."""
    state = get_context(ctx)
    with state.client() as client:
        data = list_ai_providers(client, include_disabled=all_providers)
    if state.as_json:
        state.print_json(data)
        return

    providers = data.get("providers") or []
    if not providers:
        state.console.print("[yellow]No AI providers found.[/yellow]")
        return

    table = Table(title="AI Providers")
    table.add_column("ID", style="bold")
    table.add_column("Name")
    table.add_column("Status")
    table.add_column("Models")
    for p in providers:
        status = "[green]enabled[/green]" if p.get("enabled") else "[dim]disabled[/dim]"
        models = ", ".join(str(m.get("id") or "") for m in (p.get("models") or [])) or "(none)"
        table.add_row(str(p.get("id") or ""), str(p.get("display_name") or ""), status, models)
    state.console.print(table)


@providers_app.command("enable")
def providers_enable_cmd(
    ctx: typer.Context,
    provider: Annotated[str, typer.Argument(help="Provider ID (e.g. openai, anthropic, openrouter).")],
) -> None:
    """Enable an AI provider on Edge (requires ADMIN token)."""
    state = get_context(ctx)
    with state.client() as client:
        data = patch_ai_provider(client, provider, enabled=True)
    if state.as_json:
        state.print_json(data)
        return
    state.console.print(f"[green]Enabled AI provider[/green] '{data.get('id')}'.")


@providers_app.command("disable")
def providers_disable_cmd(
    ctx: typer.Context,
    provider: Annotated[str, typer.Argument(help="Provider ID to disable.")],
) -> None:
    """Disable an AI provider on Edge (requires ADMIN token)."""
    state = get_context(ctx)
    state.confirm(f"disable AI provider '{provider.strip().lower()}'", cancel_message="Disable cancelled.")
    with state.client() as client:
        data = patch_ai_provider(client, provider, enabled=False)
    if state.as_json:
        state.print_json(data)
        return
    state.console.print(f"[yellow]Disabled AI provider[/yellow] '{data.get('id')}'.")


@providers_app.command("add-model")
def providers_add_model_cmd(
    ctx: typer.Context,
    provider: Annotated[str, typer.Argument(help="Provider ID.")],
    model_id: Annotated[str, typer.Argument(help="Model ID (e.g. gpt-4.1-mini or openai/gpt-4.1-mini).")],
    name: Annotated[str | None, typer.Option("--name", help="Optional display name.")] = None,
) -> None:
    """Add a suggested model to an AI provider catalog (requires ADMIN token)."""
    state = get_context(ctx)
    with state.client() as client:
        data = add_ai_provider_model(client, provider, model_id=model_id, display_name=name)
    if state.as_json:
        state.print_json(data)
        return
    state.console.print(
        f"[green]Added model[/green] '{data.get('id')}' to provider '{data.get('provider_id')}'.",
    )


@providers_app.command("remove-model")
def providers_remove_model_cmd(
    ctx: typer.Context,
    provider: Annotated[str, typer.Argument(help="Provider ID.")],
    model_id: Annotated[str, typer.Argument(help="Model ID to remove.")],
) -> None:
    """Remove a suggested model from an AI provider catalog (requires ADMIN token)."""
    state = get_context(ctx)
    state.confirm(
        f"remove model '{model_id.strip()}' from provider '{provider.strip().lower()}'",
        cancel_message="Removal cancelled.",
    )
    with state.client() as client:
        data = delete_ai_provider_model(client, provider, model_id=model_id)
    if state.as_json:
        state.print_json(data)
        return
    state.console.print(
        f"[green]Removed model[/green] '{data.get('model_id')}' from provider '{data.get('provider_id')}'.",
    )


@app.command("generate")
def generate_cmd(
    ctx: typer.Context,
    provider: Annotated[str, typer.Option("--provider", "-p", help="Enabled AI provider ID (see `ai providers list`).")],
    model: Annotated[str, typer.Option("--model", "-m", help="Model name.")],
    prompt: Annotated[str | None, typer.Option("--prompt", help="Prompt text.")] = None,
    file: Annotated[Path | None, typer.Option("--file", "-f", help="Read prompt text from file.")] = None,
    system_prompt: Annotated[str | None, typer.Option("--system-prompt", help="Optional system prompt.")] = None,
    temperature: Annotated[float | None, typer.Option("--temperature", min=0.0, max=2.0, help="Sampling temperature.")] = None,
) -> None:
    """Run a direct AI generation request."""
    state = get_context(ctx)
    resolved_prompt = _resolve_text_input(prompt, file, flag_name="--prompt")
    with state.client() as client:
        data = generate_ai(
            client,
            provider=provider,
            model=model,
            prompt=resolved_prompt,
            system_prompt=system_prompt,
            temperature=temperature,
        )
    if state.as_json:
        state.print_json(data)
        return
    state.console.print(str(data.get("text") or ""))


@app.command("run")
def run_cmd(
    ctx: typer.Context,
    stage: Annotated[str, typer.Option("--stage", "-s", help="AI stage ID.")],
    novel: Annotated[str, typer.Option("--novel", "-n", help="Novel ID (for cache scoping).")],
    text: Annotated[str | None, typer.Option("--text", help="Input text.")] = None,
    file: Annotated[Path | None, typer.Option("--file", "-f", help="Read input text from file.")] = None,
    title: Annotated[str | None, typer.Option("--title", help="Optional chapter title.")] = None,
    bypass_cache: Annotated[bool, typer.Option("--bypass-cache", help="Skip cached AI artifact lookup.")] = False,
) -> None:
    """Execute a saved AI stage against input text."""
    state = get_context(ctx)
    resolved_text = _resolve_text_input(text, file, flag_name="--text")
    with state.client() as client:
        data = run_ai_stage(
            client,
            ai_stage_id=stage,
            novel_id=novel,
            text=resolved_text,
            chapter_title=title,
            bypass_cache=bypass_cache,
        )
    if state.as_json:
        state.print_json(data)
        return
    print_summary(
        "AI Stage Run",
        [
            ("Provider", str(data.get("provider") or "")),
            ("Model", str(data.get("model") or "")),
            ("Cached", "yes" if data.get("cached") else "no"),
        ],
        console=state.console,
    )
    state.console.print(str(data.get("text") or ""))


@app.command("cache-clear")
def cache_clear_cmd(
    ctx: typer.Context,
    novel: Annotated[str | None, typer.Option("--novel", "-n", help="Clear cache entries for this novel ID.")] = None,
    stage: Annotated[str | None, typer.Option("--stage", "-s", help="Clear cache entries for this AI stage ID.")] = None,
) -> None:
    """Clear cached AI artifacts by novel and/or stage."""
    state = get_context(ctx)
    if not novel and not stage:
        raise ValidationError("At least one of --novel or --stage is required.")
    scope = ", ".join(part for part in (f"novel={novel}" if novel else "", f"stage={stage}" if stage else "") if part)
    state.confirm(f"clear AI cache ({scope})", cancel_message="Cache clear cancelled.")
    with state.client() as client:
        data = clear_ai_cache(client, novel_id=novel, ai_stage_id=stage)
    if state.as_json:
        state.print_json(data)
        return
    state.console.print(f"[green]Cleared {data.get('deleted', 0)} AI cache entry(ies).[/green]")
