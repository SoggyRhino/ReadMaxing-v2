from api.client import EdgeClient
from api.stages import create_regex_stage
from commands.base import Command
from ui.formatters import print_stage_summary
from ui.prompts import confirm_action, prompt_confirm, prompt_text


class CreateRegexStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="regex",
            requires_tty=True,
        )

    def run(self) -> int:
        client = EdgeClient.from_env()

        name = prompt_text(
            "Stage name:",
            required=True,
            required_error="Stage name is required.",
        )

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
                f"Rule #{rule_num} — Flags (i=ignore case, m=multiline, s=dot matches newline, g=global):",
                default="m",
            )
            rules.append(
                {
                    "pattern": pattern,
                    "replacement": replacement,
                    "flags": flags,
                },
            )
            if not prompt_confirm("Add another regex rule?", default=False):
                break

        print_stage_summary({"type": "REGEX", "name": name, "rules": rules})
        confirm_action(f"save to {client.url('/stages/regex')}")

        created = create_regex_stage(client, name=name, rules=rules)
        print(
            f"Created regex stage '{created.get('name')}' "
            f"(id={created.get('id')}, rules={len(created.get('rules') or [])}).",
        )
        return 0
