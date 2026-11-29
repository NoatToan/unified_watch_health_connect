#!/usr/bin/env bash
# Prepare the local work directory for editing the sealed secret-protocol sources.
#
#   bundle + key   decrypt and replace <work>/src and <work>/test
#   otherwise      leave existing sources alone and make sure src/ and test/ exist
#
#   scripts/secret-protocol-work.sh
#   scripts/secret-protocol-work.sh --open      # also launch $EDITOR on the work directory
#   UHA_SECRET_PROTOCOL_WORKDIR=... scripts/secret-protocol-work.sh
#
# The work directory must live outside the repository; the plaintext sources are never copied
# into the repo. Prints the work directory path on stdout.
set -euo pipefail
umask 077
source "$(dirname "${BASH_SOURCE[0]}")/secret-protocol-lib.sh"

open_editor=0
for arg in "$@"; do
    case "$arg" in
        --open) open_editor=1 ;;
        -h|--help)
            printf 'usage: %s [--open]\n' "${0##*/}"
            exit 0
            ;;
        *) die "unknown argument: $arg" ;;
    esac
done

work=$SECRET_PROTOCOL_WORK_DIR
mkdir -p "$work"
require_work_dir_outside_repo "$work"

if [[ -f "$SECRET_PROTOCOL_BUNDLE" && -n "${UHA_SECRET_PROTOCOL_KEY:-}" ]]; then
    work_tmp=$(mktemp -d "$work/.unseal.XXXXXX")
    trap 'rm -rf "$work_tmp"' EXIT

    unseal_into "$SECRET_PROTOCOL_BUNDLE" "$work_tmp"

    rm -rf "$work/src" "$work/test"
    mv "$work_tmp/x/src" "$work/src"
    if [[ -d "$work_tmp/x/test" ]]; then
        mv "$work_tmp/x/test" "$work/test"
    else
        mkdir -p "$work/test"
    fi
    note "unsealed the bundle into $work"
elif [[ -f "$SECRET_PROTOCOL_BUNDLE" ]]; then
    note "UHA_SECRET_PROTOCOL_KEY is empty; keeping the work directory as-is"
else
    note "no sealed bundle; keeping the work directory as-is"
fi

mkdir -p "$work/src" "$work/test"
printf '%s\n' "$work"

if [[ $open_editor -eq 1 ]]; then
    if [[ -n "${EDITOR:-}" ]]; then
        exec "$EDITOR" "$work"
    fi
    note "EDITOR is not set; work directory is ready"
fi
