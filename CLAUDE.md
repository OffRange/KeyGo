# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this
repository.

## Critical Rules

- **Never change security-sensitive code** (crypto, keystore, biometrics, auth, migration) without
  explicit instruction
- **Use `Result<S, E>`** from `core:util` for error handling — never exceptions for expected
  failures
- **Mirror sibling modules** when unsure — consistency over novelty
- **Keep business logic out of composables** and Android framework classes

## Build & Test

```bash
make -C rust test                      # Rust workspace tests (server tests need Postgres, see below)
make -C rust bindgen                   # Generate uniffi bindings
make -C rust db                        # Dev Postgres (docker) + migrations + dev secrets
make -C rust serve                     # Run keygo-server (starts db, adb-reverses the port to devices)
make -C rust invite [ttl=7d]           # Create an invite (also: invites, invite-revoke id=<id>)
make -C rust device                    # Redo the adb reverse after a device reconnects
make -C rust prepare                   # Refresh committed .sqlx data after changing a query
make -C rust migration name=<desc>     # Add a sqlx migration
./gradlew build                        # Full build
./gradlew test                         # All unit tests
./gradlew :app:test                    # Module-specific tests (preferred for small changes)
./gradlew assemblePlayStoreDebug       # APK build
```

- Flavors: `playStore` (default), `fdroid`. Types: `debug`, `staging`, `release`.
- CI branch: `v2`

## Tech Stack

Kotlin · AGP (versions in `gradle/libs.versions.toml`) · JVM 17 · Compile SDK 37 · Min SDK 26

## Project Structure

Android password manager using Clean Architecture per module:
`domain/` → `data/` → `presentation/` → `di/`

| Module                   | Purpose                                                                  |
|--------------------------|--------------------------------------------------------------------------|
| `:app`                   | Navigation, app-level DI, dashboard                                      |
| `:core:security`         | Crypto, Android Keystore                                                 |
| `:core:biometrics`       | Biometric prompt (`BiometricCrypto`), biometric availability             |
| `:core:identity`         | Key wrapping, auth data, proto schemas (`core/identity/src/main/proto/`) |
| `:core:item`             | Room database, login/item entities                                       |
| `:core:ui`               | Shared composables and UI utilities                                      |
| `:core:sync`             | OkHttp `HttpTransport` for the Rust `SyncClient`                         |
| `:core:util`             | Shared utilities, `Result` type                                          |
| `:feature:auth`          | Auth/session flow (login gate, biometric prompt routing)                 |
| `:feature:autofill`      | Android autofill service (framework + Chrome/inline datasets)            |
| `:feature:backup`        | Export/import + scheduled backup (see Backup Escrow)                     |
| `:feature:credit-card`   | NFC credit card scanning (APDU/ISO-DEP)                                  |
| `:feature:onboarding`    | First-run onboarding flow                                                |
| `:feature:settings`      | Settings, change password                                                |
| `:feature:*` (remaining) | `list_screen`, `item:{core,create,view}`, `credentials`, `totp`, `vault` |
| `:automation`            | `@VaultItem` annotation + automation support                             |
| `:automation-processor`  | KSP processor generating code from `@VaultItem`                          |
| `:legacy-migration`      | The whole v1 to v2 migration: main password, item import (high risk)     |
| `:core:rust`             | Rust crypto/passkey ops via UniFFI-generated Kotlin bindings; Rust sources in `rust/crates/` |

Rust workspace (`rust/`, toolchain pinned in `rust-toolchain.toml`, edition 2024):

| Crate           | Purpose                                                                       |
|-----------------|-------------------------------------------------------------------------------|
| `keygo-core`    | Key hierarchy, ids, `Sealed<T>`, shared by client and server. Crypto sits behind the `crypto` feature; the server must leave it off, so it can store wrapped keys but never hold one |
| `keygo-api`     | Sync API wire types (requests, responses, ids, tokens, `ErrorCode`) and the endpoint table, shared by server and client; no HTTP stack. JSON shapes are wire identity, pinned by `tests/wire.rs` |
| `keygo-client`  | App-only: ARK session, passkeys, TOTP, backup format, card formatting. The server must not depend on it. `keygo_client::crypto` re-exports `keygo-core` |
| `keygo-uniffi`  | UniFFI bindings exposing `keygo-client` to Kotlin (`libkeygo_bindings.so`)    |
| `keygo-opaque`  | OPAQUE (opaque-ke, ristretto255 + Argon2) client/server wrapper, `forbid(unsafe_code)` |
| `keygo-server`  | Self-hostable sync server (axum + sqlx/Postgres + clap CLI), see Sync Server  |
| `keygo-e2e`     | Test-only: drives the real `SyncClient` against the real server router (in-process, real OPAQUE and DPoP) |
| `tools/uniffi-bindgen` | Bindgen runner used by `make bindgen`                                  |

## Key Patterns

**Result type** — Sealed `Result<S, E>` with `Success`/`Failure`. Use helpers: `onSuccess()`,
`mapSuccess()`, `mapFailure()`, `zip()` (2-4 way), `getOrNull()`, `asUnitResult()`,
`Boolean.asResult()`, `S?.asResult()`.

**Koin DI** — `@Single`, `@Factory`, `@KoinViewModel`, `@Module`, `@ComponentScan`.
Composition root: `app/di/Koin.kt`. Wire dependencies in the most local owning module.

**Navigation** — Type-safe `@Serializable` route objects implementing `RouteDestination`.

**ViewModels** — `StateFlow` state, event/action/state pattern. Orchestrate use cases only.

## Security

`KeyStoreManager`, `BiometricCrypto`, `Session` (active DEK). Wrapped keys in proto
DataStore: `biometric_key_data.pb`, `password_key_data.pb`. Do not change key lifecycle, wrapping,
prompt flow, or persistence semantics without explicit instruction.

## Key Hierarchy

```
Password / Biometric
      ↓ derive / unlock
   RootKek ───────────────────── never persisted
      ↓ unwrap
   ARK (Account Root Key) ────── Session (in-memory); wrapped in account_registry.pb;
                                 optionally escrowed in backup_ark_data.pb (see Backup Escrow)
      ├─ unwrap (one per account record) → NamespaceKey ── never leaves Rust (see Account records)
      ↓ unwrap (one per vault)
   VaultKey ──────────────────── wrapped in VaultEntity.keyInformation (Room)
      ↓ unwrap (one per item)
   ItemKey ───────────────────── wrapped in ItemEntity.keyInformation (Room)
      ↓ encrypt (AAD = itemId + vaultId)
   SecretData (ciphertext) ───── stored in login/passkey/totp entity fields
```

- **RootKek** — password path: Argon2 over `(password, salt)`; biometric path: hardware
  cipher from Android Keystore. Never stored.
- **ARK** — wrapped twice: `PasswordWrappedArk` and optionally `BiometricWrappedArk`,
  both inside `ProtoAccount` in `account_registry.pb`.
- **VaultKey / ItemKey** — wrapped with AES-256-GCM; moving items between vaults
  re-wraps only the ItemKey, not the ciphertext.
- **Account records** — data owned by the account rather than a vault (the password-health
  report) goes through `AccountRecordSealer`: a fresh `NamespaceKey` per seal, wrapped by the ARK.
  Both AADs carry a domain tag (`v1:ns/key`, `v1:ns/data`) so they never encode like a vault's or
  an item's. Seal and open run inside Rust (`ArkSession.seal_record` / `open_record`); the key never
  crosses UniFFI. Only recomputable caches belong here: 2.1.0 reports used another layout and are
  simply rescanned. The namespace UUID and domains are on-disk identity, pinned by
  `namespace_aads_are_pinned` and `account_record_still_opens`.
- **AAD** (`itemId + vaultId`) — bound to every ciphertext; prevents transplant attacks.
- **Rust FFI** (`de.davis.keygo.rust`) implements all wrap/unwrap/derive operations.

## Backup Escrow

A scheduled backup runs with no user present, so it cannot reach the ARK the normal way. Scheduling
one therefore escrows a second copy of the ARK, and the export passphrase alongside it, under
Keystore aliases that deliberately do **not** require user authentication (`CipherKeyId.BackupArkKey`,
`CipherKeyId.BackupPassphraseKey`; see `BackupArkUnlocker`).

This is the one place the "ARK is never readable without authenticating" rule is relaxed, so it
carries its own rules:

- The escrow exists **only while a job is scheduled**. `CleanupBackupResourcesUseCase` releases it
  the moment no live job remains, and `reconcile()` sweeps up jobs the scheduler dropped without a
  run. `BackupWorker.MAX_ATTEMPTS` bounds retries so a deferring job cannot hold it open forever.
- `reconcile()` runs once per process start (`BackupEscrowReconciler`, an eager Koin singleton), not
  on entry to the backup screen. A dropped job produces no run to clean up after it, so the trigger
  must not depend on the user navigating anywhere; process start bounds the escrow's stale lifetime
  to a single process. Do not move it back behind a UI event.
- Both aliases set `setUnlockedDeviceRequired(true)` on API 28+. On API 26-27 that constraint does
  not exist, so on those levels the escrow is readable whenever the process runs.
- A passphrase-sealed scheduled backup is not stronger than an ARK-sealed one: both keys sit under
  the same auth-free policy.
- Do not widen the escrow's lifetime, its auth policy, or the set of callers that can read it
  without explicit instruction.

## Sync Server

`rust/crates/keygo-server` (work in progress on `feat/backend`). Deployment lives in `deploy/`
(Docker Compose: `init` profile generates secrets, `postgres` on an internal network, `api`,
Caddy as TLS proxy; `.env.example` sets `DOMAIN` and signups).

- **Layers** — `cli/` (clap: `init`, `check`, `serve`, `invite create|list|revoke`) → `api/`
  (axum routes, `ServerError` JSON errors with snake_case `ErrorCode`) → `service/` (registration,
  login, invite use cases) → `db/` (sqlx `query!` per table) / `cache/` (in-memory moka state) →
  `domain/` (validated newtypes: `Username`, `InviteCode`, `InviteHash`, ids).
  `server/` boots the pool, runs migrations, and spawns the `sweeper` that deletes expired rows.
- **Config** — `config::DeploymentConfig` is the single source for `serve` and `check`; every
  option has a `KEYGO_*` env var. Secrets are one file each in `KEYGO_SECRETS_DIR`
  (`/run/secrets`): `db_password`, `opaque_setup`, `invite_pepper`, read through typed decoders
  in `secrets.rs`. `init` creates missing ones and never overwrites.
- **API** — `/health/live`, `/api/v1/meta`, `/api/v1/auth/{register,login,step-up}/{start,finish}`,
  `/api/v1/auth/{token,logout}`, `GET /api/v1/devices`, `DELETE /api/v1/devices/{id}`,
  `DELETE /api/v1/account`. JSON is snake_case. Auth bodies are capped at `MAX_BODY_BYTES` (16 KiB).
- **Account deletion** — `DELETE /api/v1/account` requires a fresh sign-in (`FreshAuthenticated`);
  one `delete from users` cascades to every table the account owns. The client always steps up
  first (typing the password is the confirmation) and ends the local session; the local vault is
  kept. Other devices learn of it only as a plain `session_revoked` on their next call.
- **Registration** — two-step OPAQUE; `start` reserves username/user_id in the unlogged
  `pending_registrations` table (5 min TTL). `user_id` is client-generated (UUID v4) and equals the
  local user id. Unless `KEYGO_ALLOW_SIGNUPS`, an invite is required; invite codes are stored only
  as an HMAC-SHA256 under `invite_pepper`.
- **Login** — two-step OPAQUE; per-login `ServerLogin` state lives in `cache::LoginStates`
  (1 min TTL, taken at most once). Unknown usernames run against a fake record so responses never
  reveal whether an account exists — keep that property.
- **Schema** — `migrations/` is applied by `serve` on startup (`sqlx::migrate!`). Never edit a
  shipped migration; add a new one. After changing any query run `make -C rust prepare` and commit
  the `.sqlx/` data (plain builds and CI use it offline via `SQLX_OFFLINE`).

## Sensitive Areas

- **Migration** (`legacy-migration`) — preserve backward compat, smallest safe change. The v1 main
  password record is the marker for the whole migration and is cleared only by
  `RunPendingMigrationUseCase`, only after the item import has returned a verdict. Four names are
  the on-disk identity of shipped v1 data and must never change: `main-password.db`,
  `secure_element_database`, `password_manager_skey`, and the `ProtoMainPassword` field numbers.
  `OnDiskIdentityTest` pins all four.
- **Autofill** (`feature/autofill/`) — constrained by Android framework, keep conservative
- **UniFFI** — preserve memory and type safety across the FFI boundary.
- **Room schema** — check migration implications before changing entities
- **Server auth** (`keygo-opaque`, `keygo-server` secrets, OPAQUE flows, invite hashing) — treat as
  security-sensitive. `opaque_setup` and `invite_pepper` cannot be rotated without invalidating
  every account/invite; the OPAQUE suite constants (`SUITE_ID`, KSF params, `LOGIN_CONTEXT`) are
  wire/storage identity.

## Code Style

- **Brace-less `if`/`else`** for single-expression branches — even if the expression spans multiple
  lines (e.g. a `viewModelScope.launch { … }` block). Only use braces when a branch contains
  multiple statements.
- **Trailing commas** on multi-line parameter lists and collection literals.
- **Rust constructors** — ids are made with `random()`, secret material (keys, tokens, codes) with
  `generate()`. Ids the client and server share live in `keygo-core`; the wire handles `LoginId`
  and `RegistrationId` come from `random_id!` in `keygo-api`, and their `random()` needs its
  `server` feature. Server-only ids stay in `keygo-server`.

## Testing

- kotlin-test + kotlinx-coroutines-test; Compose UI tests with Espresso
- Prefer **testFixtures-provided fakes** and concrete fake implementations as the default testing
  strategy
- Use `runTest { }` and assert against `Result`
- Prefer behavior/state assertions over interaction verification
- Use **MockK only in rare cases** where interaction verification is the actual behavior under test
  (for example, validating that a side-effecting API was invoked)
- Do not use mocks as the default way to model dependencies when a fake or testFixture exists
- Run broader tests for cross-module or security changes
- **Rust fakes** — `:core:rust` uses UniFFI (not raw JNI) to generate Kotlin bindings. UniFFI emits
  `KeyWrapperInterface`/`ItemManagerInterface`/`VaultManagerInterface`/`CardFormatterInterface`/
  `CsvBackupManagerInterface`/`JsonBackupManagerInterface`/`RustPasskeyInterface`/
  `TotpServiceInterface` for test seams; fakes live in `:core:rust` testFixtures
  (`de.davis.keygo.rust`).
  Never instantiate the real UniFFI classes (`KeyWrapper()`, etc.) in JVM unit
  tests — their default constructors require the native Rust library at runtime.
  `ArkCredential(NoHandle)` is uniffi's own test constructor: it sets the handle to 0 and allocates
  no Rust object, which is how `FakeArkCredential` extends the generated class without touching the
  native library.
- **Session fakes**: the app reaches the Rust session only through the `Session` interface
  (`SessionImpl` wraps the UniFFI `ArkSessionInterface`). Its fakes live in `:core:security`
  testFixtures (`de.davis.keygo.core.security`): `FakeSession`, `FakeArkCredential`, and
  `FakeSessionFactory` for code that opens a throwaway session through `SessionFactory`.
- **Server tests** — `keygo-server` DB tests use `#[sqlx::test]` (a throwaway database per test via
  `DATABASE_URL`); run `make -C rust db` first locally. CI provides a Postgres service. Shared
  helpers live in `src/testing.rs`; API tests drive `api::router` with `tower::ServiceExt::oneshot`.
- **testFixtures + Compose plugin** — Any module with `kotlin.compose` that enables testFixtures
  must add `testFixturesImplementation(libs.androidx.compose.runtime)` to avoid "Compose Runtime
  not on classpath" compile errors. See `:core:item` for the canonical pattern.

## graphify

This project has a knowledge graph at graphify-out/ with god nodes, community structure, and
cross-file relationships.

Rules:

- For codebase questions, first run `graphify query "<question>"` when graphify-out/graph.json
  exists. Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for
  focused concepts. These return a scoped subgraph, usually much smaller than GRAPH_REPORT.md or raw
  grep output.
- If graphify-out/wiki/index.md exists, use it for broad navigation instead of raw source browsing.
- Read graphify-out/GRAPH_REPORT.md only for broad architecture review or when query/path/explain do
  not surface enough context.
- After modifying code, run `graphify update .` to keep the graph current (AST-only, no API cost).
