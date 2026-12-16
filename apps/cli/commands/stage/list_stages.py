import json
import questionary
import sys
import urllib.error
import urllib.parse
import urllib.request
from commands.base import Command
from commands.cloudflare.env import get_env_value
from datetime import datetime, timezone
from typing import Any

PAGE_LIMIT = 20
INFO_MAX_LEN = 50

TYPE_LABELS = {
    "REGEX": "Regex",
    "AI": "AI",
    "TTS": "TTS",
}


def _truncate(text: str, max_len: int = INFO_MAX_LEN) -> str:
    collapsed = " ".join(text.split())
    if len(collapsed) <= max_len:
        return collapsed
    return collapsed[: max_len - 3].rstrip() + "..."


def _fetch_json(url: str, auth_token: str) -> dict[str, Any]:
    req = urllib.request.Request(
        url,
        method="GET",
        headers={
            "Authorization": f"Bearer {auth_token}",
            "Accept": "application/json",
            "User-Agent": "readmaxing-cli/0.1",
        },
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))
    return None


def fetch_stages_page(
    worker_url: str,
    auth_token: str,
    *,
    page: int = 1,
    limit: int = PAGE_LIMIT,
) -> dict[str, Any]:
    query = urllib.parse.urlencode({"page": page, "limit": limit})
    base = worker_url.rstrip("/")
    try:
        return _fetch_json(f"{base}/stages?{query}", auth_token)
    except urllib.error.HTTPError as exc:
        if exc.code != 404:
            raise
        data = _fetch_json(f"{base}/stages/regex?{query}", auth_token)
        for stage in data.get("stages") or []:
            if isinstance(stage, dict) and not stage.get("type"):
                stage["type"] = "REGEX"
        return data


def _stage_type(stage: dict[str, Any]) -> str:
    raw = str(stage.get("type") or "").upper()
    if raw in TYPE_LABELS:
        return raw
    if "rules" in stage:
        return "REGEX"
    if "model_name" in stage and "user_prompt_template" in stage:
        return "AI"
    if "engine_id" in stage and "model_name" in stage:
        return "TTS"
    return raw or "UNKNOWN"


def _format_rule(rule: dict[str, Any]) -> str:
    pattern = str(rule.get("pattern") or "")
    flags = str(rule.get("flags") or "")
    replacement = rule.get("replacement", "")
    rep_display = "(delete)" if replacement == "" else repr(replacement)
    return f"/{pattern}/{flags} -> {rep_display}"


def _stage_preview_info(stage: dict[str, Any]) -> str:
    kind = _stage_type(stage)
    if kind == "REGEX":
        rules = stage.get("rules") or []
        if not rules:
            return "(no rules)"
        parts = [_format_rule(r) for r in rules if isinstance(r, dict)]
        return _truncate("; ".join(parts))

    if kind == "AI":
        provider = str(stage.get("provider") or "").strip()
        model_name = str(stage.get("model_name") or "").strip()
        model_info = (
            f"{provider}/{model_name}"
            if provider and model_name
            else (model_name or provider)
        )
        prompt = str(stage.get("user_prompt_template") or "").strip()
        if model_info and prompt:
            return _truncate(f"{model_info} — {prompt}")
        return _truncate(model_info or prompt)

    if kind == "TTS":
        engine_id = str(stage.get("engine_id") or "").strip()
        model_name = str(stage.get("model_name") or "").strip()
        model_info = (
            f"{engine_id}/{model_name}"
            if engine_id and model_name
            else (model_name or engine_id)
        )
        audio_parts = []
        if stage.get("audio_format"):
            audio_parts.append(str(stage["audio_format"]))
        if stage.get("sample_rate_hz") is not None:
            audio_parts.append(f"{stage['sample_rate_hz']}Hz")
        if stage.get("bitrate_kbps") is not None:
            audio_parts.append(f"{stage['bitrate_kbps']}kbps")
        audio_info = ", ".join(audio_parts)
        if model_info and audio_info:
            return _truncate(f"{model_info} ({audio_info})")
        return _truncate(model_info or audio_info)

    return ""


def _format_choice_label(stage: dict[str, Any]) -> str:
    kind = _stage_type(stage)
    type_label = TYPE_LABELS.get(kind, kind)
    name = str(stage.get("name") or "(unnamed)")
    info = _stage_preview_info(stage)
    if info:
        return f"{type_label:<5} {name}  {info}"
    return f"{type_label:<5} {name}"


def print_stage_summary(stage: dict[str, Any]) -> None:
    kind = _stage_type(stage)
    type_label = TYPE_LABELS.get(kind, kind)
    name = str(stage.get("name") or "(unnamed)")
    stage_id = stage.get("id", "")
    created_at = stage.get("created_at")

    print()
    print("Stage Summary")
    print("-------------")
    print(f"Type    : {type_label}")
    print(f"Name    : {name}")
    print(f"ID      : {stage_id}")
    if isinstance(created_at, (int, float)):
        created_utc = datetime.fromtimestamp(created_at, tz=timezone.utc).strftime(
            "%Y-%m-%d %H:%M:%S UTC",
        )
        print(f"Created : {created_utc}")

    if kind == "REGEX":
        rules = stage.get("rules") or []
        print(f"Rules   : {len(rules)}")
        for idx, rule in enumerate(rules, start=1):
            if isinstance(rule, dict):
                print(f"  #{idx} {_format_rule(rule)}")
    elif kind == "AI":
        provider = stage.get("provider") or "(none)"
        model_name = stage.get("model_name") or "(none)"
        temperature = stage.get("temperature")
        system_prompt = stage.get("system_prompt")
        user_prompt_template = stage.get("user_prompt_template") or ""
        print(f"Provider: {provider}")
        print(f"Model   : {model_name}")
        if temperature is not None:
            print(f"Temp    : {temperature}")
        print(f"System  : {system_prompt if system_prompt else '(none)'}")
        print(f"Prompt  : {user_prompt_template}")
    elif kind == "TTS":
        engine_id = stage.get("engine_id") or "(none)"
        model_name = stage.get("model_name") or "(none)"
        audio_format = stage.get("audio_format") or "(none)"
        sample_rate_hz = stage.get("sample_rate_hz")
        bitrate_kbps = stage.get("bitrate_kbps")
        config = stage.get("config") if isinstance(stage.get("config"), dict) else {}
        print(f"Engine  : {engine_id}")
        print(f"Model   : {model_name}")
        print(f"Audio   : {audio_format}, {sample_rate_hz} Hz, {bitrate_kbps} kbps")
        print(f"Config  : {json.dumps(config)}")
    print()


class ListStagesCommand(Command):
    def __init__(self):
        super().__init__(
            name="list",
            aliases=("list-stages", "ls"),
        )

    def run(self) -> int:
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

        page = 1
        while True:
            try:
                data = fetch_stages_page(worker_url, auth_token, page=page, limit=PAGE_LIMIT)
            except urllib.error.HTTPError as exc:
                detail = exc.reason
                try:
                    raw = exc.read().decode("utf-8")
                    err_body = json.loads(raw)
                    if isinstance(err_body, dict) and err_body.get("error"):
                        detail = str(err_body["error"])
                except Exception:
                    pass
                print(f"HTTP {exc.code} from {worker_url}/stages: {detail}", file=sys.stderr)
                return 1
            except urllib.error.URLError as exc:
                print(f"Failed to reach {worker_url}/stages: {exc.reason}", file=sys.stderr)
                return 1

            stages = data.get("stages") or []
            pagination = data.get("pagination") or {}
            total = int(pagination.get("total", len(stages)))
            total_pages = int(pagination.get("total_pages", 1 if stages else 0))

            if total == 0 or not stages:
                print("No stages in the database.")
                return 0

            if not (sys.stdin.isatty() and sys.stdout.isatty()):
                for stage in stages:
                    print(_format_choice_label(stage))
                return 0

            choices: list[questionary.Choice] = [
                questionary.Choice(title=_format_choice_label(stage), value=stage)
                for stage in stages
            ]
            if pagination.get("has_next"):
                choices.append(questionary.Choice(title="Next page ->", value="__next__"))
            if pagination.get("has_prev"):
                choices.append(questionary.Choice(title="<- Previous page", value="__prev__"))

            prompt = f"Stages (page {page}/{max(total_pages, 1)}, {total} total):"
            selected = questionary.select(prompt, choices=choices).ask()
            if selected is None:
                return 0
            if selected == "__next__":
                page += 1
                continue
            if selected == "__prev__":
                page = max(1, page - 1)
                continue

            print_stage_summary(selected)
            return 0
