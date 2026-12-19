from pathlib import Path
from typing import Annotated

import typer

from api.ai import clear_ai_cache, generate_ai, run_ai_stage
from api.client import ValidationError
from context import get_context
from ui.formatters import print_summary

app = typer.Typer(help="Run AI generation, AI stages, and manage AI cache.", no_args_is_help=True)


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


@app.command("generate")
def generate_cmd(
    ctx: typer.Context,
    provider: Annotated[str, typer.Option("--provider", "-p", help="AI provider (gemini | cloudflare).")],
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
