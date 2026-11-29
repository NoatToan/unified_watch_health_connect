#!/usr/bin/env bash
# Unseal the encrypted secret-protocol bundle into this module's build directory.
#
#   bundle + key   decrypt, validate and replace build/unlocked atomically
#   no bundle      delete any previous plaintext and exit 0 (stub-only build)
#   empty key      same as no bundle (locked build)
#   wrong key      exit non-zero; the build fails instead of compiling a partial tree
#
#   UHA_SECRET_PROTOCOL_KEY=... scripts/secret-protocol-unlock.sh
#   SECRET_PROTOCOL_UNLOCK_DIR=... scripts/secret-protocol-unlock.sh   # override, used by tests
#
# Runs from Gradle (unlockSecretProtocol) and directly. Never prints the key or source contents.
set -euo pipefail
umask 077
source "$(dirname "${BASH_SOURCE[0]}")/secret-protocol-lib.sh"

out=${SECRET_PROTOCOL_UNLOCK_DIR:-"$SECRET_PROTOCOL_REPO_ROOT/secret-protocol/impl/build/unlocked"}

# The output is wiped unconditionally below, so reject an override that could hit the wrong tree.
case "$out" in
    ""|"/") die "refusing to use an unsafe unlock directory: '$out'" ;;
esac
[[ "$out" != "$SECRET_PROTOCOL_REPO_ROOT" ]] \
    || die "refusing to use the repository root as the unlock directory"

# Stale plaintext must never survive a locked build, so clear the output before any early exit.
rm -rf "$out"

if [[ ! -f "$SECRET_PROTOCOL_BUNDLE" ]]; then
    note "no sealed bundle; building with the plaintext stub only"
    exit 0
fi

if [[ -z "${UHA_SECRET_PROTOCOL_KEY:-}" ]]; then
    note "UHA_SECRET_PROTOCOL_KEY is empty; sealed bundle skipped, building with the plaintext stub only"
    exit 0
fi

parent=$(dirname "$out")
mkdir -p "$parent"
work=$(mktemp -d "$parent/.unseal.XXXXXX")
trap 'rm -rf "$work"' EXIT

unseal_into "$SECRET_PROTOCOL_BUNDLE" "$work"

# Stage next to the output so replacing it is a single rename on the same filesystem.
staging="$work/out"
mkdir -p "$staging"
cp -R "$work/x/src" "$staging/src"
if [[ -d "$work/x/test" ]]; then
    cp -R "$work/x/test" "$staging/test"
fi

rm -rf "$out"
mv "$staging" "$out"
note "unsealed the bundle into $out"
