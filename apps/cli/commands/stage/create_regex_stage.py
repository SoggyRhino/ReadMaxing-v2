import json
import questionary
import sys
import urllib.error
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from typing import Any


def create_regex_stage(
    worker_url: str,
    auth_token: str,
    *,
    name: str,
    rules: list[dict[str, str]],
) -> dict[str, Any]:
    payload = {
        "name": name,
        "rules": rules,
    }
    url = f"{worker_url.rstrip('/')}/stages/regex"
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        method="POST",
        headers={
            "Authorization": f"Bearer {auth_token}",
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


class CreateRegexStageCommand(Command):
    def __init__(self) -> None:
        super().__init__(
            name="regex",
        )

    def run(self) -> int:
        if not (sys.stdin.isatty() and sys.stdout.isatty()):
            print("Interactive input requires a TTY.", file=sys.stderr)
            return 1

        worker_url = get_env_value("WORKER_URL").strip().rstrip("/")
        if not worker_url:
            print("WORKER_URL is not set in environment or .env.local", file=sys.stderr)
            return 1

        auth_token = get_env_value("ADMIN_TOKEN").strip()
        if not auth_token:
            print(
                "ADMIN_TOKEN is not set in environment or .env.local",
                file=sys.stderr,
            )
            return 1

        name = questionary.text("Stage name:").ask()
        if name is None:
            return 0
        name = name.strip()
        if not name:
            print("Stage name is required.", file=sys.stderr)
            return 1

        rules: list[dict[str, str]] = []
        while True:
            rule_num = len(rules) + 1
            pattern = questionary.text(f"Rule #{rule_num} — Find pattern:").ask()
            if pattern is None:
                return 0
            if not pattern:
                print("Find pattern is required.", file=sys.stderr)
                return 1

            replacement = questionary.text(
                f"Rule #{rule_num} — Replacement (empty to delete; use $1, "
                f"$2 for capture groups):",
            ).ask()
            if replacement is None:
                return 0

            flags = questionary.text(
                f"Rule #{rule_num} — Flags (i=ignore case, m=multiline, s=dot matches "
                f"newline, g=global):",
                default="m",
            ).ask()
            if flags is None:
                return 0

            rules.append(
                {
                    "pattern": pattern,
                    "replacement": replacement,
                    "flags": flags.strip(),
                },
            )

            add_more = (
                questionary.confirm("Add another regex rule?", default=False).ask()
            )
            if not add_more:
                break

        print()
        print("Regex Stage Summary")
        print("-------------------")
        print(f"Name  : {name}")
        print(f"Rules : {len(rules)}")
        for idx, rule in enumerate(rules, start=1):
            rep_display = "(delete)" if rule["replacement"] == "" else repr(
                rule["replacement"],
            )
            print(f"  #{idx} /{rule['pattern']}/{rule['flags']} -> {rep_display}")
        print()

        try:
            answer = input(
                f"Press Enter to save to {worker_url}/stages/regex (or type 'n' / "
                f"Ctrl+C to cancel): ",
            ).strip().lower()
        except (KeyboardInterrupt, EOFError):
            print("\nCancelled.")
            return 0
        if answer not in ("", "y", "yes"):
            print("Cancelled.")
            return 0

        try:
            created = create_regex_stage(
                worker_url,
                auth_token,
                name=name,
                rules=rules,
            )
        except urllib.error.HTTPError as exc:
            detail = exc.reason
            try:
                raw = exc.read().decode("utf-8")
                err_body = json.loads(raw)
                if isinstance(err_body, dict) and err_body.get("error"):
                    detail = str(err_body["error"])
            except Exception:
                pass
            print(f"HTTP {exc.code} from {worker_url}/stages/regex: {detail}", file=sys.stderr)
            return 1
        except urllib.error.URLError as exc:
            print(f"Failed to reach {worker_url}/stages/regex: {exc.reason}", file=sys.stderr)
            return 1

        print(
            f"Created regex stage '{created.get('name')}' "
            f"(id={created.get('id')}, rules={len(created.get('rules') or [])}).",
        )
        return 0
