import json
from pathlib import Path
import sys
from typing import Annotated, Sequence

import typer

# Ensure apps/cli is importable when invoked from any caller CWD via `uv run --project apps/cli`
_CLI_DIR = str(Path(__file__).resolve().parent)
if _CLI_DIR not in sys.path:
    sys.path.insert(0, _CLI_DIR)

from api.client import ApiError, ConfigError, ValidationError
from commands import ai, auth, cursors, novels, pipelines, stages, work
from context import AppContext
from ui.prompts import UserCancelled

app = typer.Typer(
    name="readmaxing",
    help="ReadMaxing CLI — manage novels, stages, pipelines, cursors, and auth.",
    no_args_is_help=True,
    pretty_exceptions_enable=False,
)


@app.callback()
def root_callback(
    ctx: typer.Context,
    url: Annotated[str | None, typer.Option("--url", envvar="WORKER_URL", help="Override Edge API base URL.")] = None,
    token: Annotated[str | None, typer.Option("--token", help="Override bearer auth token.")] = None,
    as_json: Annotated[bool, typer.Option("--json", help="Emit machine-readable JSON output.")] = False,
    yes: Annotated[bool, typer.Option("--yes", "-y", help="Skip confirmation prompts.")] = False,
    no_input: Annotated[bool, typer.Option("--no-input", help="Disable interactive prompts.")] = False,
) -> None:
    ctx.obj = AppContext(
        url=url,
        token=token,
        as_json=as_json,
        yes=yes,
        no_input=no_input,
    )


app.add_typer(auth.app, name="auth")
app.add_typer(auth.app, name="cf", hidden=True)
app.add_typer(novels.app, name="novel")
app.add_typer(stages.app, name="stage")
app.add_typer(pipelines.app, name="pipeline")
app.add_typer(cursors.app, name="cursor")
app.add_typer(ai.app, name="ai")
app.add_typer(work.app, name="work")


def main(argv: Sequence[str] | None = None) -> int:
    args = list(sys.argv[1:] if argv is None else argv)
    wants_json = "--json" in args
    try:
        app(args=args, standalone_mode=False)
        return 0
    except typer.Exit as exc:
        return int(exc.exit_code)
    except UserCancelled:
        return 0
    except (ConfigError, ValidationError, ApiError, RuntimeError) as exc:
        if wants_json:
            print(json.dumps({"error": str(exc)}), file=sys.stderr)
        else:
            print(str(exc), file=sys.stderr)
        return 1
    except Exception as exc:
        # Click/Typer UsageError / BadParameter etc.
        if hasattr(exc, "show"):
            exc.show()
            return int(getattr(exc, "exit_code", 2))
        raise


if __name__ == "__main__":
    raise SystemExit(main())
