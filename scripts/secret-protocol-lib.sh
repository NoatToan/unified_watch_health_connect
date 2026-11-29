#!/usr/bin/env bash
# Shared helpers for the sealed secret-protocol bundle. Source this file; do not execute it.
#
# The passphrase never appears in argv: GPG reads it from fd 3 (a process substitution of the
# value of UHA_SECRET_PROTOCOL_KEY), and plaintext only ever lives in a mode-700 temp directory
# under the target tree, removed on exit. Callers must have run `set -euo pipefail` and `umask 077`.

# Repository root, resolved from this file's location (scripts/ sits directly under it).
SECRET_PROTOCOL_REPO_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
SECRET_PROTOCOL_BUNDLE="$SECRET_PROTOCOL_REPO_ROOT/secret-protocol/impl/sealed/secret-protocol.tar.gz.gpg"
# Default local work directory for editing/sealing; always outside the repository.
SECRET_PROTOCOL_WORK_DIR=${UHA_SECRET_PROTOCOL_WORKDIR:-"$HOME/.unified-health-secret-protocol"}

# Prints a diagnostic to stderr and exits non-zero.
die() {
    printf 'secret-protocol: %s\n' "$*" >&2
    exit 1
}

# Prints a non-fatal note to stderr.
note() {
    printf 'secret-protocol: %s\n' "$*" >&2
}

# Fails unless the passphrase is present and non-empty.
require_key() {
    [[ -n "${UHA_SECRET_PROTOCOL_KEY:-}" ]] \
        || die "UHA_SECRET_PROTOCOL_KEY is empty; export the key to seal or unseal the bundle"
}

# Refuses a work directory that is inside the repository (plaintext must stay outside it).
require_work_dir_outside_repo() {
    local work=$1 work_real repo_real
    work_real=$(cd "$work" && pwd -P) || die "cannot resolve work directory: $work"
    repo_real=$(cd "$SECRET_PROTOCOL_REPO_ROOT" && pwd -P)
    case "$work_real/" in
        "$repo_real"/*) die "work directory must live outside the repository: $work_real" ;;
    esac
}

# Encrypts standard input to $1 with GPG symmetric AES-256, passphrase from the environment.
gpg_encrypt() {
    local out=$1
    gpg --batch --yes --quiet --no-symkey-cache --pinentry-mode loopback \
        --symmetric --cipher-algo AES256 --passphrase-fd 3 --output "$out" \
        3< <(printf '%s' "$UHA_SECRET_PROTOCOL_KEY")
}

# Decrypts bundle $1 into plaintext file $2, passphrase from the environment.
gpg_decrypt() {
    local bundle=$1 out=$2
    gpg --batch --yes --quiet --no-symkey-cache --pinentry-mode loopback \
        --passphrase-fd 3 --decrypt --output "$out" "$bundle" \
        3< <(printf '%s' "$UHA_SECRET_PROTOCOL_KEY")
}

# Validates the entry list of a decrypted tar: relative paths only, no `..` component, and every
# entry under src/ or test/ (the only two trees the bundle may carry).
validate_tar_entries() {
    local list=$1 entry normalized
    while IFS= read -r entry; do
        normalized=${entry#./}
        case "$normalized" in
            /*) die "bundle entry is an absolute path: $entry" ;;
        esac
        case "/$normalized/" in
            *"/../"*) die "bundle entry escapes the archive: $entry" ;;
        esac
        case "$normalized" in
            src|src/*|test|test/*) ;;
            *) die "unexpected bundle entry outside src/ or test/: $entry" ;;
        esac
    done < "$list"
}

# Decrypts bundle $1 into a validated plaintext tree at $2/x (the work directory must exist).
unseal_into() {
    local bundle=$1 work=$2
    local tar_file="$work/bundle.tar.gz" list="$work/entries" dest="$work/x"

    gpg_decrypt "$bundle" "$tar_file" \
        || die "cannot decrypt the bundle; wrong UHA_SECRET_PROTOCOL_KEY or corrupt file"

    # A corrupt or truncated archive fails here, before anything is extracted.
    tar -tzf "$tar_file" > "$list" || die "the decrypted bundle is not a valid tar.gz"

    validate_tar_entries "$list"

    mkdir -p "$dest"
    tar -xzf "$tar_file" -C "$dest" --no-same-owner --no-same-permissions \
        || die "cannot extract the decrypted bundle"

    [[ -d "$dest/src" ]] || die "the bundle has no src/ directory"
    rm -f "$tar_file" "$list"
}
