from dataclasses import dataclass
import re
from typing import Any, Callable
from stages.stage import ChapterContext, Stage, StageError, StageRuntime

_FLAG_MAP: dict[str, int] = {
    "i": re.IGNORECASE,
    "m": re.MULTILINE,
    "s": re.DOTALL,
}

MAX_REGEX_RULES = 100
MAX_REGEX_PATTERN_LENGTH = 2000


def _read_brace_quantifier(pattern: str, start: int) -> tuple[bool, int] | None:
    """Parse `{m}`, `{m,}`, or `{m,n}` starting at `start` (pointing to `{`).

    Returns `(is_repeating, end_index)` where `end_index` is one past `}`, or
    `None` if the brace does not form a valid quantifier.
    """
    end = pattern.find("}", start + 1)
    if end == -1:
        return None
    body = pattern[start + 1 : end]
    if not body:
        return None
    parts = body.split(",")
    if len(parts) == 1:
        if not parts[0].isdigit():
            return None
        return int(parts[0]) > 1, end + 1
    if len(parts) == 2:
        low, high = parts
        if not low.isdigit():
            return None
        if high == "":
            return True, end + 1
        if not high.isdigit():
            return None
        return int(high) > 1, end + 1
    return None


def _check_unsafe_pattern(pattern: str) -> None:
    """Reject regexes with nested repeating quantifiers prone to catastrophic backtracking."""
    if len(pattern) > MAX_REGEX_PATTERN_LENGTH:
        raise ValueError(
            f"Regex pattern length {len(pattern)} exceeds limit of {MAX_REGEX_PATTERN_LENGTH}",
        )

    # Stack frames track whether the current group contains a repeating quantifier.
    group_stack: list[bool] = []
    in_char_class = False
    i = 0
    length = len(pattern)

    while i < length:
        ch = pattern[i]
        if ch == "\\":
            i += 2
            continue
        if in_char_class:
            if ch == "]":
                in_char_class = False
            i += 1
            continue
        if ch == "[":
            in_char_class = True
            i += 1
            continue
        if ch == "(":
            group_stack.append(False)
            i += 1
            continue
        if ch == ")":
            if group_stack:
                inner_has_repeat = group_stack.pop()
                j = i + 1
                outer_repeats = False
                if j < length and pattern[j] in ("+", "*"):
                    outer_repeats = True
                    j += 1
                elif j < length and pattern[j] == "{":
                    parsed = _read_brace_quantifier(pattern, j)
                    if parsed is not None:
                        outer_repeats, j = parsed
                if inner_has_repeat and outer_repeats:
                    raise ValueError(
                        "Potentially unsafe nested quantifier detected (ReDoS risk)",
                    )
                if group_stack and (inner_has_repeat or outer_repeats):
                    group_stack[-1] = True
                i = j
                continue
            i += 1
            continue
        if ch in ("+", "*"):
            if group_stack:
                group_stack[-1] = True
            i += 1
            continue
        if ch == "{":
            parsed = _read_brace_quantifier(pattern, i)
            if parsed is not None:
                is_repeat, end_idx = parsed
                if is_repeat and group_stack:
                    group_stack[-1] = True
                i = end_idx
                continue
        i += 1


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
        if len(self.rules) > MAX_REGEX_RULES:
            raise StageError(
                f"Regex stage '{name}' has {len(self.rules)} rules (limit: {MAX_REGEX_RULES})",
                stage_type="REGEX",
                step_order=step_order,
                retryable=False,
            )
        self._compiled: list[tuple[re.Pattern[str], Callable[[re.Match[str]], str]]] = []
        for idx, rule in enumerate(self.rules, start=1):
            try:
                _check_unsafe_pattern(rule.pattern)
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
