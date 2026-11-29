# Secret-protocol boundary

`:secret-protocol:api` is the plaintext, readable and stable contract. The rest of the app talks
only to it: `SecretAuth` (selected with `Set<SecretAuth>.select(vendor, capability)`), its
`SecretAuthCapability` set, the Huawei/Xiaomi channel and request/result types, and
`UnsupportedSecretAuthException`. Implementations are Hilt `@Binds @IntoSet` contributions; the
plaintext stub advertises zero capabilities, so the app compiles and behaves as if the feature were
absent until a real implementation is present.

`:secret-protocol:impl` is where the real implementation lives, sealed. Only a plaintext
`StubSecretAuth` is checked in here. The sealed core is added separately, unsealed into this module
for an authorized build only, and must never be committed as plaintext.

## Environment

- `UHA_SECRET_PROTOCOL_KEY` — key/passphrase used to unseal the encrypted bundle during an
  authorized build. Never commit it or write it to a file in the repo.
- `UHA_SECRET_PROTOCOL_READ=1` — explicit opt-in required before a person or agent may read the
  unsealed sources.

## Sealed paths

- `secret-protocol/impl/sealed/` — the encrypted implementation bundle.
- `secret-protocol/impl/build/unlocked/` — plaintext output of an authorized unseal; generated,
  never committed.
- `~/.unified-health-secret-protocol/` — local work directory outside the repository, default for
  the sealing/unsealing scripts.

## Local tooling

The bundle is GPG symmetric AES-256. `gpg` must be on `PATH`; scripts are plain Bash.

- `scripts/secret-protocol-work.sh` — prepare `UHA_SECRET_PROTOCOL_WORKDIR` (default
  `~/.unified-health-secret-protocol`) for editing: unseal the bundle into it when a key is set,
  otherwise keep the existing sources. `--open` launches `$EDITOR` on the directory. Prints the
  work directory path.
- `scripts/secret-protocol-seal.sh` — encrypt `<work>/src` (and `test/` when present) into the
  bundle. Refuses a work directory inside the repository and prints only file count and size.
- `scripts/secret-protocol-unlock.sh` — run automatically before Kotlin/KSP compilation in
  `:secret-protocol:impl`. No bundle or empty key: delete `build/unlocked` and exit 0 (stub-only
  build). Bundle and key: decrypt, validate the archive paths and atomically replace
  `build/unlocked`. A wrong key or corrupt bundle fails the build.

Environment:

- `UHA_SECRET_PROTOCOL_KEY` — passphrase for sealing/unsealing; never write it into the repo.
- `UHA_SECRET_PROTOCOL_WORKDIR` — optional work directory override; must stay outside the repo.
- `SECRET_PROTOCOL_UNLOCK_DIR` — optional unseal output override, for tests.
- `UHA_SECRET_PROTOCOL_READ=1` — gate for reading unsealed sources, as above.

Gradle 9 forwards the client environment to the daemon for the unlock task, so exporting or
clearing `UHA_SECRET_PROTOCOL_KEY` between builds takes effect immediately. If a build ever
appears to use a stale value, run `./gradlew --stop` (or a one-off `./gradlew --no-daemon`);
both were verified with this build.

## Rule

The bundle carries protocol logic only. No vendor secrets, CAKs, signing keys, keystores or native
`.so` libraries go in it; device/account secrets are read from the user or the device at runtime
and stay in memory.
