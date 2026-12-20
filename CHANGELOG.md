# Changelog

## 1.0.0-rc1 — implemented, untested

Semantic release versions replace the previous development labels. No compilation, JUnit execution, live-server tests or performance benchmark was run for this update. The checklist in README.md is a validation plan.

### Phase 0 — Fixes and pure logic coverage
- `/adm anticheat` is the canonical route; `/adm-connect` is deprecated for one release. Removed the standalone anticheat root that encouraged misuse of Bukkit's colon namespace.
- Added a Java-only Paper PluginLoader/MavenLibraryResolver for Kotlin/H2/Connector-J; retained regular JAR packaging, no shading. Missing JDBC driver has a clear self-check error.
- Added JUnit coverage sources for durations/overflow/combined units, escalation, tier ranks; scope/import/screen tests were added alongside their phases. Implemented, untested.

### Phase 1 — Shared JDBC storage
- Configurable H2 or MySQL/MariaDB with the existing single worker and 128-job bounded queue. Persisted random server-id, idempotent schema migrations through version 8, startup JDBC probe and MySQL migration advisory lock.
- Shared punishment/name/history data, sequence-based polling and optional proxy invalidation. Only authoritative DB reads may authorize live effects; inbound invalidations are coalesced/rate-limited.
- Freeze, staff recovery and offline inventory tables remain server-local. Restoring another server's inventory/location is intentionally unsafe, so those are isolated.
- Storage-info and HUD show backend, server-id and sync age. DB failures omit credentials; no automatic backend data transfer or unverified reconnection guarantee.

### Phase 2 — Scoped punishments
- Global/server bans and global/server/world mutes/warnings. Existing rows become global; history/HUD/audit include scope; server-scoped pre-login enforcement.
- Same-scope escalation; world warnings never escalate into bans. Cached mute scope sets support world changes/overlapping expiry without SQL in chat.
- `-s <server-id>` and `-w <world>` flags. Deliberate ambiguity resolution: silence uses `--silent`, not the conflicting `-s` spelling.

### Phase 3 — Imports
- Console-capable `/adm import`, dry-run by default, explicit apply, dedupe/import keys, imported origin, timestamps/reasons and conservative newer-row protection.
- Vanilla UUID/IP ban JSON; adjustable readonly JDBC LiteBans table/view and column mappings, per-run kind selection. No unverified schema is hardcoded; mappings require owner validation.
- Legacy-ADM import is deliberately refused without a validated legacy schema. Original files remain untouched.

### Phase 4 — Offline inventory
- Full inventory/armor/offhand and vanilla Ender Chest snapshots serialized on the main thread, committed asynchronously to server-local DB tables.
- Timestamped read-only snapshots, explicit pending edit mode, compare-before-apply, whole-swap-batch conflict rejection, staff notices and structured audit.
- Safer limitation: offline edits reorder slots within an inventory; no transfers between snapshot and staff inventory. This avoids implementing unsafe escrow/duplication behavior. Online live/provider editing and self-edit remain.
- Old YAML snapshots are retained, not blindly imported/restored. Exact pending data must match before deletion; replay recognizes an already-applied batch.

### Phase 5 — Feature modules
- Paginated scoped banlist command/HUD; bounded/throttled/retrying async Discord notifications, default off, address redaction and no rendered screens.
- Cached-only PlaceholderAPI expansion; public PM/tell/reply/ignore with mute checks/session cleanup; chat word/regex filtering with cancel/censor/warn/auto-mute and staff alerts.
- Appeals command/HUD with conditional claims, reasons, normal punishment-service revocation and crash reconciliation. All new features have independent module toggles.

### Phase 6 — Punishment screens
- Versioned `screens.yml` with ban/tempban/ipban/kick text templates and validated reload. Literal placeholders, render-time remaining time, timezone/date, staff/ID/privacy options and appeal text.
- Shared renderer for login denial, live/HUD/import/sync effects after durable DB writes; plain fallback. Optional bounded pre-kick title/sound delay; console/player preview, confirmed self-test, Settings HUD entry.
- These are disconnect text screens, not GUIs. No resource pack is required for defaults; a custom font needs client-side resources to appear as intended.

### Phase 7 — Compatibility, reliability and QoL
- Paper version/Folia guard and Java-only Spigot refusal entry point; optional dependencies isolated. UUID-first name handling and wider recorded names for Bedrock identities.
- Per-label command disabling, one-time conflict hints, visible-player/capped completion and optional capped offline-name cache. Vault fallback and AuthMe-authenticated staff recovery.
- Documented Vulcan/Themis opt-in bypass bridges; existing Grim bridge retained. Matrix bridge deliberately omitted without vendor-confirmed documentation. External vanish overlap warning.
- Backed-up missing-key config migration, managed config-version, English/Italian common messages with English fallback, clickable help, doctor, sanitized dump, first-run guidance and optional one-shot update notice.
- Combined/week durations, reason presets, configurable/silent broadcasts, undo, visible online staff and player summary. Optional persistent vanish defaults false.
- Fixed stale global mute notice after mutechat toggles, WorldGuard-denied TPA retaining a busy flag, world-control suggestions, frozen projectile damage and self-inventory mixed-view drag risk.
- Reduced idle combat tasks; freeze memory tracks online participants, not all stored offline freezes. Bounded the shared config/support I/O queue at 64, kept SQL/network away from gameplay handlers, moved TPA settings writes off-thread with atomic replacement.
- Fixed overlapping-scope mute cache invalidation, import expiry sentinel parsing, duplicate import indexes, concurrent migration races, pending-edit baseline/deletion checks, claim result handling and processing timestamps. Support/config/DB errors avoid raw secrets.
- **CoreProtect adapter remains blocked:** API could not be obtained. Upload CoreProtect's JAR in Dependencies; no speculative API calls were added. Existing audit remains available. Simple Voice Chat/BetterTeams/BetterStasis/FakeSeed remain optional ordering/detection only, not new vendor-specific adapters.

### Phase 8 — Release prep
- Version 1.0.0-rc1 in Gradle, both descriptors, application version, banner fallback and README. Updated author/description/website/API/dependencies and all permission descriptions/defaults.
- Rewrote owner-first README, retained updated developer API/threading/provider guidance, compatibility matrix, operational limits, import/MySQL/proxy/screens documentation and expanded manual checklist.

### Unverified / not implemented
- Compilation after each phase could not be run in this workspace; neither could JUnit or any live-server/backend/integration test. No RAM/TPS benchmark was run. Every implementation is untested.
- Minimum/latest Paper behavior, optional API compatibility/downloads, H2 upgrades, MySQL/MariaDB SQL/migration concurrency, proxy forwarding, client disconnect rendering and crash/item-conservation scenarios all need staging validation.
- CoreProtect API adapter, Matrix exemption bridge, arbitrary legacy imports and offline cross-player item transfers are not implemented for the safety/dependency reasons above.
- Italian includes common messages and English fallback, not a claim of full translation. LiteBans requires explicit verified table/view mappings; it is not an auto-discovered-schema importer.