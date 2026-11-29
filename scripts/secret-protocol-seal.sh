#!/usr/bin/env bash
# Seal the local secret-protocol sources into the encrypted bundle in the repository.
#
#   UHA_SECRET_PROTOCOL_KEY=... scripts/secret-protocol-seal.sh
#   UHA_SECRET_PROTOCOL_WORKDIR=... scripts/secret-protocol-seal.sh   # default ~/.unified-health-secret-protocol
#
# The work directory must live outside the repository and contain src/ (plus test/ if present).
# Only the encrypted bundle is written inside the repo; this script never prints the key or any
# source contents, only the number and size of the sealed files.
set -euo pipefail
umask 077
source "$(dirname "${BASH_SOURCE[0]}")/secret-protocol-lib.sh"

require_key

work=$SECRET_PROTOCOL_WORK_DIR
[[ -d "$work/src" ]] || die "work directory has no src/: $work"
require_work_dir_outside_repo "$work"

paths=(src)
if [[ -d "$work/test" ]]; then
    paths+=(test)
fi

mkdir -p "$(dirname "$SECRET_PROTOCOL_BUNDLE")"
tmp_bundle=$(mktemp "$(dirname "$SECRET_PROTOCOL_BUNDLE")/.secret-protocol.XXXXXX")
trap 'rm -f "$tmp_bundle"' EXIT

# Plaintext goes from tar's stdout straight into GPG; the passphrase travels on fd 3 only.
tar -C "$work" -czf - "${paths[@]}" | gpg_encrypt "$tmp_bundle" \
    || die "sealing failed"

# The bundle is an OpenPGP message, so summarise the same selection with a second plaintext-only
# pipe instead of reading the encrypted file.
listing=$(tar -C "$work" -czf - "${paths[@]}" | tar -tvzf -) || die "cannot list the sealed selection"
entries=0
files=0
while IFS= read -r line; do
    [[ -n "$line" ]] || continue
    entries=$((entries + 1))
    case "$line" in
        -*) files=$((files + 1)) ;;
    esac
done <<< "$listing"
size=$(wc -c < "$tmp_bundle" | tr -d ' ')

mv "$tmp_bundle" "$SECRET_PROTOCOL_BUNDLE"
printf 'sealed %s file(s), %s entries, %s bytes into %s\n' \
    "$files" "$entries" "$size" "${SECRET_PROTOCOL_BUNDLE#"$SECRET_PROTOCOL_REPO_ROOT"/}"
