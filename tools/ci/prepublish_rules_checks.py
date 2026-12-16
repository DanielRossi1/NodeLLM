"""Regression checks for the scanner's token rules: each rule fires on a synthetic token and skips placeholders.

Every synthetic token is assembled at runtime from fragments, so this file carries no token-shaped literal.
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from prepublish_scan import COMPILED, scan_text  # noqa: E402


def kinds_for(text: str) -> set[str]:
    findings: list = []
    scan_text("sample.txt", text, findings, COMPILED)
    return {kind for _, _, kind, _ in findings}


SYNTHETIC = {
    "github-fine-grained-pat": "github" + "_pat_" + "11ABCDEFGH0123456789_abcdefghijklmnop",
    "slack-token": "xox" + "b-" + "1234567890-abcdefABCDEF",
    "jwt": "ey" + "J" + "hbGciOiJIUzI1" + "." + "eyJzdWIiOiIxMjM0NTY3" + "." + "SflKxwRJSMeKKF2QT4",
    "bearer-token": "Bea" + "rer " + "A1b2C3d4E5f6G7h8I9j0kLmN",
    "huggingface-token": "hf" + "_" + "AbCdEfGhIjKlMnOpQrStUvWxYz0123",
    "github-token": "gh" + "p_" + "0123456789abcdefghijklmnopqrstuvwxyzAB",
    "aws-access-key": "AK" + "IA" + "0123456789ABCDEF",
    "google-api-key": "AI" + "za" + "SyD9x3Lq7Vb2Nm5Kp8Rt1Wy4Zc6Hj0Ue3Ia",
    "api-key-sk": "sk" + "-" + "abcdefghijklmnopqrstuvwxyz0123456789",
    "private-key": "-----BEGIN " + "OPENSSH PRIVATE KEY-----",
}

# Placeholders and documentation forms must not fire the token rules.
PLACEHOLDERS = [
    "Authorization: Bearer <token>",
    'Authorization: Bearer ${TOKEN}',
    "Authorization: Bearer $TOKEN",
    "Authorization: Bearer example-token-value-1234567890",
    "Authorization: Bearer xxxxxxxxxxxxxxxxxxxxxxxxxxxx",
    "Authorization: Bearer my-placeholder-token-value-12",
    "Authorization: Bearer dummy-token-value-1234567890",
    "Authorization: Bearer redacted-value-1234567890abc",
    "Authorization: Bearer short",
]


def check_each_rule_fires() -> None:
    for rule, token in SYNTHETIC.items():
        found = kinds_for(f"value {token} end")
        assert rule in found, f"rule {rule} did not fire on its synthetic token; fired: {sorted(found)}"


def check_placeholders_are_skipped() -> None:
    for line in PLACEHOLDERS:
        found = kinds_for(line)
        assert "bearer-token" not in found, f"bearer-token fired on a placeholder: {line!r}"


def check_short_tokens_are_skipped() -> None:
    too_short = {
        "github_pat_" + "short": "github-fine-grained-pat",
        "xox" + "b-123": "slack-token",
    }
    for text, rule in too_short.items():
        assert rule not in kinds_for(text), f"{rule} fired on a token below its minimum length"


def main() -> int:
    check_each_rule_fires()
    check_placeholders_are_skipped()
    check_short_tokens_are_skipped()
    print("prepublish token rule checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
