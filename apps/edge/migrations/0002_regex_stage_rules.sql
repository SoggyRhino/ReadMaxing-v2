ALTER TABLE regex_stages ADD COLUMN rules_json TEXT NOT NULL DEFAULT '[]';

UPDATE regex_stages
SET rules_json = json_array(
    json_object(
        'pattern', pattern,
        'replacement', replacement,
        'flags', COALESCE(flags, 'm')
    )
);

ALTER TABLE regex_stages DROP COLUMN pattern;
ALTER TABLE regex_stages DROP COLUMN replacement;
ALTER TABLE regex_stages DROP COLUMN flags;
