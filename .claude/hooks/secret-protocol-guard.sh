#!/usr/bin/env python3
"""PreToolUse guard for the sealed secret-protocol implementation.

Blocks Claude tool access to `secret-protocol/impl/` and to the owner work directory
(`~/.unified-health-secret-protocol`) unless the machine environment has
`UHA_SECRET_PROTOCOL_READ=1`. Build/test commands for the module stay allowed.

This is a guardrail for Claude sessions, not DRM: the at-rest protection is the GPG
bundle plus the fact that plaintext only exists in a gitignored build directory.
"""

import json
import os
import re
import sys

# The plaintext stub and build file under secret-protocol/impl are public scaffolding;
# the real implementation lives only in the GPG bundle and the decrypted build dir, so
# those two directories (plus the owner work dir) are what the guard protects.
# Compare as path segments: `impl/build.gradle.kts` is NOT under `impl/build/`.
SEALED_DIRS = ("secret-protocol/impl/build", "secret-protocol/impl/sealed")
WORK_DIR_MARKERS = (".unified-health-secret-protocol",)

# Commands that can read or exfiltrate file contents. Build commands (gradlew, git status)
# do not match, so `./gradlew :secret-protocol:impl:test` is allowed.
READ_CMDS = re.compile(
    r"\b(cat|less|more|head|tail|sed|awk|grep|rg|find|ls|tree|xxd|strings|open|code|"
    r"bat|nl|od|tac|cut|sort|uniq|diff|jq|base64|md5|shasum|openssl|gpg|tar|zip|cp|mv|"
    r"rsync|scp|curl|wget|python3?|perl|ruby|node)\b"
    r"|\bgit\s+(show|diff|log|blame|grep)\b"
)

DENY_REASON = (
    "The sealed secret-protocol implementation is not readable from this session. "
    "Set UHA_SECRET_PROTOCOL_READ=1 in the machine environment to read the unlocked "
    "sources (and UHA_SECRET_PROTOCOL_KEY for a build with the sealed bundle). "
    "Public code imports only secret-protocol/api; the plaintext stub and build file "
    "under secret-protocol/impl are scaffold, not the sealed core."
)


def _under_sealed_dir(path: str) -> bool:
    return any(
        path == marker or path.startswith(marker + "/") or (marker + "/") in path
        for marker in SEALED_DIRS
    )


def is_sealed(value: str) -> bool:
    if not value:
        return False
    path = value.replace("\\", "/")
    return _under_sealed_dir(path) or any(marker in path for marker in WORK_DIR_MARKERS)


def deny() -> None:
    print(
        json.dumps(
            {
                "hookSpecificOutput": {
                    "hookEventName": "PreToolUse",
                    "permissionDecision": "deny",
                    "permissionDecisionReason": DENY_REASON,
                }
            }
        )
    )
    sys.exit(0)


def main() -> None:
    if os.environ.get("UHA_SECRET_PROTOCOL_READ") == "1":
        return
    try:
        data = json.load(sys.stdin)
    except Exception:
        # A malformed hook payload must not brick every tool call; the permission layer
        # still applies its own rules.
        return

    tool = data.get("tool_name", "")
    tool_input = data.get("tool_input") or {}

    if tool in ("Read", "Edit", "Write", "NotebookEdit", "MultiEdit"):
        target = (
            tool_input.get("file_path")
            or tool_input.get("notebook_path")
            or tool_input.get("path")
            or ""
        )
        if is_sealed(target):
            deny()
    elif tool in ("Grep", "Glob"):
        if any(
            is_sealed(tool_input.get(key) or "")
            for key in ("path", "pattern", "glob")
        ):
            deny()
    elif tool == "Bash":
        command = tool_input.get("command") or ""
        if is_sealed(command) and READ_CMDS.search(command):
            deny()


if __name__ == "__main__":
    main()
