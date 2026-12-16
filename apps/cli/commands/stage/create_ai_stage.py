import questionary
from api.client import EdgeClient
from api.stages import (
    DEFAULT_AI_MODELS,
    DEFAULT_AI_TEMPERATURE,
    create_ai_stage,
)
from commands.base import Command
from ui.formatters import print_stage_summary
from ui.prompts import (
    confirm_action,
    prompt_float,
    prompt_optional_text,
    prompt_select,
    prompt_text,
)


class CreateAIStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="ai",
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()

        name = prompt_text(
            "Stage name:",
            required=True,
            required_error="Stage name is required.",
        )
        provider = prompt_select(
            "AI provider:",
            [
                questionary.Choice(
                    title="gemini (Google AI Studio via AI Gateway)",
                    value="gemini",
                ),
                questionary.Choice(
                    title="cloudflare (Workers AI)",
                    value="cloudflare",
                ),
            ],
        )
        model_name = prompt_text(
            "Model name:",
            default=DEFAULT_AI_MODELS[provider],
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
        temperature = prompt_float(
            "Temperature (0.0 to 2.0):",
            default=DEFAULT_AI_TEMPERATURE,
            min_value=0.0,
            max_value=2.0,
            label="Temperature",
        )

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
        confirm_action(f"save to {client.url('/stages/ai')}")

        created = create_ai_stage(
            client,
            name=name,
            provider=provider,
            model_name=model_name,
            system_prompt=system_prompt,
            user_prompt_template=user_prompt_template,
            temperature=temperature,
        )
        print(
            f"Created AI stage '{created.get('name')}' "
            f"(id={created.get('id')}, provider={created.get('provider')}, "
            f"model={created.get('model_name')}).",
        )
        return 0
