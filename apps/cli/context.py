from dataclasses import dataclass, field
import json
from typing import Any, Callable, TypeVar

from rich.console import Console
import typer

from api.client import EdgeClient, ValidationError
from ui.prompts import confirm_action, is_tty

T = TypeVar("T")


@dataclass
class AppContext:
    url: str | None = None
    token: str | None = None
    as_json: bool = False
    yes: bool = False
    no_input: bool = False
    console: Console = field(default_factory=Console)
    err_console: Console = field(default_factory=lambda: Console(stderr=True))

    @property
    def interactive(self) -> bool:
        return not self.no_input and is_tty()

    def client(
        self,
        *,
        require_auth: bool = True,
        allow_bootstrap: bool = False,
        url_override: str | None = None,
        token_override: str | None = None,
        url_hint: str = "or pass --url",
        token_hint: str = "or pass --token",
    ) -> EdgeClient:
        return EdgeClient.from_env(
            require_auth=require_auth,
            allow_bootstrap=allow_bootstrap,
            worker_url=url_override or self.url,
            auth_token=token_override or self.token,
            url_hint=url_hint,
            token_hint=token_hint,
        )

    def require_interactive(self, prompt_fn: Callable[[], T], *, hint: str) -> T:
        if not self.interactive:
            raise ValidationError(f"Interactive input disabled or unavailable. {hint}")
        return prompt_fn()

    def confirm(
        self,
        action_desc: str,
        *,
        cancel_message: str = "Cancelled.",
    ) -> None:
        if self.yes:
            return
        if not self.interactive:
            raise ValidationError(
                f"Confirmation required to {action_desc}. Re-run with --yes to confirm non-interactively.",
            )
        confirm_action(action_desc, cancel_message=cancel_message)

    def print_json(self, data: Any) -> None:
        self.console.print_json(json.dumps(data, ensure_ascii=False))


def get_context(ctx: typer.Context) -> AppContext:
    if isinstance(ctx.obj, AppContext):
        return ctx.obj
    return AppContext()
