import json
from typing import Annotated, Any

import questionary
import typer

from api.ai import list_ai_providers
from api.client import EdgeClient, ValidationError
from api.stages import (
    DEFAULT_AI_TEMPERATURE,
    DEFAULT_TTS_AUDIO_FORMAT,
    DEFAULT_TTS_BITRATE_KBPS,
    DEFAULT_TTS_SAMPLE_RATE_HZ,
    ENGINE_ID_PATTERN,
    MAX_TTS_BITRATE_KBPS,
    MAX_TTS_SAMPLE_RATE_HZ,
    MIN_TTS_BITRATE_KBPS,
    MIN_TTS_SAMPLE_RATE_HZ,
    create_ai_stage,
    create_regex_stage,
    create_tts_engine,
    create_tts_stage,
    list_stages,
    list_tts_engines,
)
from context import AppContext, get_context
from ui.formatters import format_stage_label, print_stage_summary, print_stages_table, print_tts_engine_summary
from ui.prompts import (
    browse_paginated,
    prompt_confirm,
    prompt_float,
    prompt_int,
    prompt_json_object,
    prompt_optional_text,
    prompt_select,
    prompt_text,
)

app = typer.Typer(help="Manage processing stages and TTS engines.", no_args_is_help=True)
create_app = typer.Typer(help="Create a new stage or TTS engine.", no_args_is_help=True)
app.add_typer(create_app, name="create")


def _prompt_and_create_tts_engine(state: AppContext, client: EdgeClient) -> dict[str, Any]:
    engine_id = prompt_text("Engine ID slug (e.g. kokoro, chatterbox, piper):").lower()
    if not engine_id or not ENGINE_ID_PATTERN.match(engine_id):
        raise ValidationError("Engine ID must use lowercase letters, digits, '-' or '_'.")
    name = prompt_text("Engine display name:", required=True, required_error="Engine display name is required.")
    description = prompt_optional_text("Description (optional; leave empty for none):")
    param_schema = prompt_json_object("Parameter schema JSON object (optional):", default="{}", label="Parameter schema")

    if not state.as_json:
        print_tts_engine_summary(
            {"id": engine_id, "name": name, "description": description, "param_schema": param_schema},
        )
    state.confirm(f"save to {client.url('/stages/tts/engines')}")

    created = create_tts_engine(
        client,
        engine_id=engine_id,
        name=name,
        description=description,
        param_schema=param_schema,
    )
    if not state.as_json:
        state.console.print(f"[green]Created TTS engine[/green] '{created.get('name')}' (id={created.get('id')}).")
    return created


def _select_or_create_engine(state: AppContext, client: EdgeClient) -> dict[str, Any]:
    engines = list_tts_engines(client)
    if not engines:
        state.console.print("No TTS engines registered yet. Register one first:")
        return _prompt_and_create_tts_engine(state, client)

    choices = [
        questionary.Choice(
            title=f"{e.get('id')} ({e.get('name')})" if e.get("name") else str(e.get("id")),
            value=e,
        )
        for e in engines
    ]
    choices.append(questionary.Choice(title="+ Register new TTS engine", value="__new__"))
    chosen = prompt_select("TTS engine:", choices)
    if chosen == "__new__":
        return _prompt_and_create_tts_engine(state, client)
    return chosen


@app.command("list")
def list_cmd(
    ctx: typer.Context,
    stage_type: Annotated[
        str | None,
        typer.Option("--type", "-t", help="Filter by stage type (regex | ai | tts)."),
    ] = None,
    page: Annotated[int, typer.Option(min=1, help="Page number.")] = 1,
    limit: Annotated[int, typer.Option(min=1, max=100, help="Items per page.")] = 20,
) -> None:
    """List stages in the database."""
    state = get_context(ctx)
    if stage_type is not None and stage_type.strip().lower() not in ("regex", "ai", "tts"):
        raise ValidationError("--type must be one of: regex, ai, tts.")

    with state.client() as client:
        if state.as_json or not state.interactive:
            data = list_stages(client, stage_type_filter=stage_type, page=page, limit=limit)
            if state.as_json:
                state.print_json(data)
                return
            stages = [s for s in (data.get("stages") or []) if isinstance(s, dict)]
            if not stages:
                state.console.print("No stages in the database.")
                return
            print_stages_table(stages, console=state.console)
            return

        selected = browse_paginated(
            title="Stages",
            fetch_page=lambda p, lim: list_stages(client, stage_type_filter=stage_type, page=p, limit=lim),
            items_key="stages",
            format_label=format_stage_label,
            empty_message="No stages in the database.",
        )
        if selected is not None:
            print_stage_summary(selected)


@create_app.command("regex")
def create_regex_cmd(ctx: typer.Context) -> None:
    """Create a regex text-replacement stage."""
    state = get_context(ctx)
    if not state.interactive:
        raise ValidationError("Creating a regex stage interactively requires a TTY (disable --no-input).")

    with state.client() as client:
        name = prompt_text("Stage name:", required=True, required_error="Stage name is required.")
        rules: list[dict[str, str]] = []
        while True:
            rule_num = len(rules) + 1
            pattern = prompt_text(
                f"Rule #{rule_num} — Find pattern:",
                required=True,
                strip=False,
                required_error="Find pattern is required.",
            )
            replacement = prompt_text(
                f"Rule #{rule_num} — Replacement (empty to delete; use $1, $2 for capture groups):",
                strip=False,
            )
            flags = prompt_text(
                f"Rule #{rule_num} — Flags (i=ignore case, m=multiline, s=dot matches newline):",
                default="m",
            )
            rules.append({"pattern": pattern, "replacement": replacement, "flags": flags})
            if not prompt_confirm("Add another regex rule?", default=False):
                break

        if not state.as_json:
            print_stage_summary({"type": "REGEX", "name": name, "rules": rules})
        state.confirm(f"save to {client.url('/stages/regex')}")
        created = create_regex_stage(client, name=name, rules=rules)

    if state.as_json:
        state.print_json(created)
        return
    state.console.print(
        f"[green]Created regex stage[/green] '{created.get('name')}' "
        f"(id={created.get('id')}, rules={len(created.get('rules') or [])}).",
    )


@create_app.command("ai")
def create_ai_cmd(ctx: typer.Context) -> None:
    """Create an AI transformation stage."""
    state = get_context(ctx)
    if not state.interactive:
        raise ValidationError("Creating an AI stage interactively requires a TTY (disable --no-input).")

    with state.client() as client:
        catalog = list_ai_providers(client, include_disabled=False)
        providers = [p for p in (catalog.get("providers") or []) if isinstance(p, dict) and p.get("id")]
        if not providers:
            raise ValidationError("No AI providers are enabled on Edge. Enable one via `ai providers enable <id>`.")

        name = prompt_text("Stage name:", required=True, required_error="Stage name is required.")
        provider = prompt_select(
            "AI provider:",
            [
                questionary.Choice(
                    title=f"{p.get('display_name') or p['id']} ({p['id']})",
                    value=str(p["id"]),
                )
                for p in providers
            ],
        )
        selected_provider = next(p for p in providers if str(p["id"]) == provider)
        catalog_models = [
            m for m in (selected_provider.get("models") or []) if isinstance(m, dict) and m.get("id")
        ]
        if catalog_models:
            custom_sentinel = "__custom__"
            model_choices = [
                questionary.Choice(
                    title=(
                        f"{m['display_name']} ({m['id']})"
                        if m.get("display_name") and m["display_name"] != m["id"]
                        else str(m["id"])
                    ),
                    value=str(m["id"]),
                )
                for m in catalog_models
            ]
            model_choices.append(questionary.Choice(title="Custom model ID...", value=custom_sentinel))
            chosen_model = prompt_select("Model:", model_choices)
            if chosen_model == custom_sentinel:
                model_name = prompt_text(
                    "Custom model ID:",
                    required=True,
                    required_error="Model name is required.",
                )
            else:
                model_name = chosen_model
        else:
            model_name = prompt_text(
                "Model name:",
                required=True,
                required_error="Model name is required.",
            )
        system_prompt = prompt_optional_text(
            "System prompt (optional; leave empty for none):",
            preserve_raw=True,
        )
        user_prompt_template = prompt_text(
            "User prompt template (use {{text}} for chapter text):",
            required=True,
            strip=False,
            required_error="User prompt template is required.",
        )
        max_temp = 1.0 if provider == "anthropic" else 2.0
        temperature = prompt_float(
            f"Temperature (0.0 to {max_temp}):",
            default=DEFAULT_AI_TEMPERATURE,
            min_value=0.0,
            max_value=max_temp,
            label="Temperature",
        )

        if not state.as_json:
            print_stage_summary(
                {
                    "type": "AI",
                    "name": name,
                    "provider": provider,
                    "model_name": model_name,
                    "system_prompt": system_prompt,
                    "user_prompt_template": user_prompt_template,
                    "temperature": temperature,
                },
            )
        state.confirm(f"save to {client.url('/stages/ai')}")
        created = create_ai_stage(
            client,
            name=name,
            provider=provider,
            model_name=model_name,
            system_prompt=system_prompt,
            user_prompt_template=user_prompt_template,
            temperature=temperature,
        )

    if state.as_json:
        state.print_json(created)
        return
    state.console.print(
        f"[green]Created AI stage[/green] '{created.get('name')}' "
        f"(id={created.get('id')}, provider={created.get('provider')}, model={created.get('model_name')}).",
    )


@create_app.command("tts")
def create_tts_cmd(ctx: typer.Context) -> None:
    """Create a TTS audio synthesis stage."""
    state = get_context(ctx)
    if not state.interactive:
        raise ValidationError("Creating a TTS stage interactively requires a TTY (disable --no-input).")

    with state.client() as client:
        selected_engine = _select_or_create_engine(state, client)
        engine_id = str(selected_engine.get("id") or "").strip()
        if not engine_id:
            raise ValidationError("Selected engine has no ID.")

        name = prompt_text("Stage name:", required=True, required_error="Stage name is required.")
        model_name = prompt_text("Model name:", required=True, required_error="Model name is required.")
        audio_format = prompt_text(
            "Audio format (e.g. opus, mp3, wav):",
            default=DEFAULT_TTS_AUDIO_FORMAT,
            required=True,
            required_error="Audio format is required.",
        ).lower()
        sample_rate_hz = prompt_int(
            f"Sample rate Hz ({MIN_TTS_SAMPLE_RATE_HZ}-{MAX_TTS_SAMPLE_RATE_HZ}):",
            default=DEFAULT_TTS_SAMPLE_RATE_HZ,
            min_value=MIN_TTS_SAMPLE_RATE_HZ,
            max_value=MAX_TTS_SAMPLE_RATE_HZ,
            label="Sample rate",
        )
        bitrate_kbps = prompt_int(
            f"Bitrate kbps ({MIN_TTS_BITRATE_KBPS}-{MAX_TTS_BITRATE_KBPS}):",
            default=DEFAULT_TTS_BITRATE_KBPS,
            min_value=MIN_TTS_BITRATE_KBPS,
            max_value=MAX_TTS_BITRATE_KBPS,
            label="Bitrate",
        )

        param_schema = selected_engine.get("param_schema")
        if isinstance(param_schema, dict) and param_schema:
            state.console.print(f"Engine '{engine_id}' param schema: {json.dumps(param_schema)}")

        config = prompt_json_object("Engine config JSON object:", default="{}", label="Config")

        if not state.as_json:
            print_stage_summary(
                {
                    "type": "TTS",
                    "name": name,
                    "engine_id": engine_id,
                    "model_name": model_name,
                    "audio_format": audio_format,
                    "sample_rate_hz": sample_rate_hz,
                    "bitrate_kbps": bitrate_kbps,
                    "config": config,
                },
            )
        state.confirm(f"save to {client.url('/stages/tts')}")
        created = create_tts_stage(
            client,
            name=name,
            engine_id=engine_id,
            model_name=model_name,
            sample_rate_hz=sample_rate_hz,
            bitrate_kbps=bitrate_kbps,
            audio_format=audio_format,
            config=config,
        )

    if state.as_json:
        state.print_json(created)
        return
    state.console.print(
        f"[green]Created TTS stage[/green] '{created.get('name')}' "
        f"(id={created.get('id')}, engine={created.get('engine_id')}, model={created.get('model_name')}).",
    )


@create_app.command("tts-engine")
def create_tts_engine_cmd(ctx: typer.Context) -> None:
    """Register a new TTS engine."""
    state = get_context(ctx)
    if not state.interactive:
        raise ValidationError("Registering a TTS engine interactively requires a TTY (disable --no-input).")
    with state.client() as client:
        created = _prompt_and_create_tts_engine(state, client)
    if state.as_json:
        state.print_json(created)
