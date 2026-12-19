from dataclasses import dataclass
import re
from typing import Any, Callable
from stages.stage import ChapterContext, Stage, StageError, StageRuntime

_FLAG_MAP: dict[str, int] = {
    "i": re.IGNORECASE,
    "m": re.MULTILINE,
    "s": re.DOTALL,
}


@dataclass(frozen=True)
class RegexRule:
    pattern: str
    replacement: str
    flags: str = "m"


def _parse_flags(raw_flags: str) -> int:
    combined = 0
    for ch in raw_flags:
        if ch.isspace():
            continue
        flag = _FLAG_MAP.get(ch.lower())
        if flag is None:
            raise ValueError(
                f"Unsupported regex flag '{ch}' (supported flags: i, m, s)",
            )
        combined |= flag
    return combined


def _compile_replacement(template: str) -> Callable[[re.Match[str]], str]:
    """Parse JS-style $1/$2/$$ replacement tokens without Python backslash-escape pitfalls."""
    tokens: list[tuple[str, str]] = []
    buf: list[str] = []
    i = 0
    length = len(template)

    while i < length:
        if template[i] == "$" and i + 1 < length:
            nxt = template[i + 1]
            if nxt == "$":
                buf.append("$")
                i += 2
                continue
            if nxt.isdigit():
                if buf:
                    tokens.append(("lit", "".join(buf)))
                    buf.clear()
                j = i + 1
                while j < length and template[j].isdigit():
                    j += 1
                tokens.append(("group", template[i + 1 : j]))
                i = j
                continue
        buf.append(template[i])
        i += 1

    if buf:
        tokens.append(("lit", "".join(buf)))

    def apply(match: re.Match[str]) -> str:
        parts: list[str] = []
        for kind, val in tokens:
            if kind == "lit":
                parts.append(val)
            else:
                group_idx = int(val)
                if 1 <= group_idx <= match.re.groups:
                    parts.append(match.group(group_idx) or "")
                else:
                    parts.append(f"${val}")
        return "".join(parts)

    return apply


class RegexStage(Stage):
    def __init__(
        self,
        *,
        stage_id: str,
        name: str,
        step_order: int,
        rules: list[RegexRule],
    ) -> None:
        super().__init__(
            stage_type="REGEX",
            stage_id=stage_id,
            name=name,
            step_order=step_order,
        )
        self.rules = tuple(rules)
        self._compiled: list[tuple[re.Pattern[str], Callable[[re.Match[str]], str]]] = []
        for idx, rule in enumerate(self.rules, start=1):
            try:
                flags = _parse_flags(rule.flags)
                compiled_pattern = re.compile(rule.pattern, flags)
            except (ValueError, re.error) as exc:
                raise StageError(
                    f"Invalid regex in rule #{idx} of stage '{name}': {exc}",
                    stage_type="REGEX",
                    step_order=step_order,
                    retryable=False,
                ) from exc
            self._compiled.append((compiled_pattern, _compile_replacement(rule.replacement)))

    @classmethod
    def from_step(cls, step: dict[str, Any]) -> "RegexStage":
        config = step.get("config") if isinstance(step.get("config"), dict) else {}
        raw_rules = config.get("rules") or []
        rules = [
            RegexRule(
                pattern=str(r["pattern"]),
                replacement=str(r.get("replacement", "")),
                flags=str(r.get("flags", "m")),
            )
            for r in raw_rules
            if isinstance(r, dict)
        ]
        return cls(
            stage_id=str(step.get("stage_id") or ""),
            name=str(step.get("stage_name") or "(unnamed)"),
            step_order=int(step.get("step_order") or 1),
            rules=rules,
        )

    def run(self, ctx: ChapterContext, runtime: StageRuntime | None = None) -> ChapterContext:
        text = ctx.text
        for pattern, replace_fn in self._compiled:
            text = pattern.sub(replace_fn, text)
        ctx.text = text
        return ctx
