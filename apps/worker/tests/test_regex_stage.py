import unittest
from stages.regex_stage import RegexRule, RegexStage
from stages.stage import ChapterContext, StageError


class TestRegexStage(unittest.TestCase):
    def _ctx(self, text: str) -> ChapterContext:
        return ChapterContext(
            novel_id="novel-1",
            pipeline_id="pipe-1",
            chapter_number=1,
            chapter_title="Ch 1",
            text=text,
        )

    def test_applies_multiple_rules_with_capture_groups_and_flags(self) -> None:
        stage = RegexStage(
            stage_id="r1",
            name="Clean",
            step_order=1,
            rules=[
                RegexRule(pattern=r"\[TL:.*?\]", replacement="", flags="s"),
                RegexRule(pattern=r"^chapter\s+(\d+):\s*(.+)$", replacement="Chapter $1 - $2", flags="im"),
                RegexRule(pattern=r"USD (\d+)", replacement="$$$1", flags="m"),
            ],
        )

        raw = "[TL: multi\nline note]chapter 12: Dawn\nPrice: USD 50 and USD 99."
        out = stage.run(self._ctx(raw))
        self.assertEqual(out.text, "Chapter 12 - Dawn\nPrice: $50 and $99.")

    def test_dollar_zero_is_literal_and_preserves_out_of_range_digits(self) -> None:
        stage = RegexStage(
            stage_id="r0",
            name="DollarZero",
            step_order=1,
            rules=[
                RegexRule(pattern=r"cost (\w+)", replacement="$0.50 $1 $09", flags="m"),
            ],
        )
        out = stage.run(self._ctx("cost foo"))
        self.assertEqual(out.text, "$0.50 foo $09")

    def test_literal_backslashes_in_replacement_do_not_crash(self) -> None:
        stage = RegexStage(
            stage_id="r2",
            name="Backslash",
            step_order=1,
            rules=[RegexRule(pattern=r"foo", replacement=r"a\sb\1", flags="m")],
        )
        out = stage.run(self._ctx("foo foo"))
        self.assertEqual(out.text, r"a\sb\1 a\sb\1")

    def test_rejects_removed_g_flag_and_invalid_pattern(self) -> None:
        with self.assertRaises(StageError) as flag_ctx:
            RegexStage(
                stage_id="r3",
                name="BadFlag",
                step_order=2,
                rules=[RegexRule(pattern="abc", replacement="", flags="g")],
            )
        self.assertFalse(flag_ctx.exception.retryable)
        self.assertEqual(flag_ctx.exception.step_order, 2)

        with self.assertRaises(StageError) as pat_ctx:
            RegexStage(
                stage_id="r4",
                name="BadPattern",
                step_order=3,
                rules=[RegexRule(pattern="[unclosed", replacement="", flags="m")],
            )
        self.assertFalse(pat_ctx.exception.retryable)
        self.assertEqual(pat_ctx.exception.step_order, 3)

    def test_rejects_redos_nested_quantifiers_and_limits(self) -> None:
        from stages.regex_stage import MAX_REGEX_PATTERN_LENGTH, MAX_REGEX_RULES

        for unsafe in (r"(a+)+", r"(a*)*", r"(.*a){2,}", r"([a-z]+)+$", r"(a{1,5}){2,}"):
            with self.assertRaises(StageError) as ctx:
                RegexStage(
                    stage_id="r-unsafe",
                    name="Unsafe",
                    step_order=1,
                    rules=[RegexRule(pattern=unsafe, replacement="", flags="m")],
                )
            self.assertFalse(ctx.exception.retryable)

        # Escaped parens/quantifiers and non-nested groups remain valid.
        safe = RegexStage(
            stage_id="r-safe",
            name="Safe",
            step_order=1,
            rules=[
                RegexRule(pattern=r"\(a+\)\+", replacement="X", flags="m"),
                RegexRule(pattern=r"([a-z]+)-(\d+)", replacement="$1:$2", flags="m"),
            ],
        )
        self.assertEqual(safe.run(self._ctx("(aaa)+ foo-12")).text, "X foo:12")

        with self.assertRaises(StageError):
            RegexStage(
                stage_id="r-long",
                name="TooLong",
                step_order=1,
                rules=[RegexRule(pattern="a" * (MAX_REGEX_PATTERN_LENGTH + 1), replacement="")],
            )

        with self.assertRaises(StageError):
            RegexStage(
                stage_id="r-many",
                name="TooMany",
                step_order=1,
                rules=[RegexRule(pattern="a", replacement="b") for _ in range(MAX_REGEX_RULES + 1)],
            )


if __name__ == "__main__":
    unittest.main()
