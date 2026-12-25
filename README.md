# ADM — Advanced Admin Management

**1.1.0-rc1 · voidles02 · implemented, untested**

ADM combines staff tools, moderation, inventory inspection, reports, combat-logout penalties, scoped punishments and an inventory-based control panel. This is a release candidate, not a verified production release. No compilation, JUnit execution, live-server integration tests or performance benchmarks were run for this update. Back up your data and use a staging server first. See [CHANGELOG.md](CHANGELOG.md) for phase-by-phase changes and deliberate limitations.

## Requirements

- Paper **1.21.4 through 1.21.x**, Java 21. No NMS or vanilla player-file editing.
- Spigot and Folia are unsupported. A Java-only legacy entry point reports the requirement on Spigot; the Paper entry point refuses Folia/unsupported Minecraft versions before creating services. The descriptor's Folia flag only permits that refusal to execute; it does **not** mean Folia support.
- Internet access to Maven Central on first library resolution. A Java Paper `PluginLoader` uses `MavenLibraryResolver` for Kotlin stdlib 2.0.21, H2 2.3.232 and MySQL Connector/J 9.2.0. Ordinary Gradle `implementation` dependencies are not assumed to be bundled into the JAR. Nothing is shaded or relocated.
- H2 is the default; no database server is necessary. MySQL/MariaDB is optional. Use the `jdbc:mysql:` protocol for either with Connector/J.

## Quick start

1. Stop the server, back up the ADM directory/database, replace the ADM JAR, then start Paper.
2. ADM adds missing bundled keys to `config.yml`, `messages.yml`, `hud.yml` and `screens.yml`, backing up existing changed files as `*.bak-<timestamp>`. Existing values are preserved. It also installs `lang/en.yml` and `lang/it.yml`. An empty `server-id` becomes a persisted random UUID.
3. Run `adm doctor`, `adm storage-info`, and `ADM-Console` in console. A missing JDBC driver produces a clear error naming the driver and the Paper library loader.
4. With LuckPerms, ADM reconciles `moderator`, `admin`, `owner` on startup: weights 10/50/100, managed permissions and inheritance. It never assigns users or grants op. Example: `lp user Alice parent set admin`, then `lp user Alice primarygroup set admin`. Use console or an authorized LP administrator.
5. Open `/adm-hud`. Check permissions, configure appeal text/URL in `screens.yml`, and optionally set MySQL, imports or webhooks. Restart after changing module toggles, storage, server-id, root labels or disabled commands.

Automatic vanish defaults off. Fake join/leave messages default on for manual vanish transitions. Freeze and combat-log bypasses require explicit opt-in permissions; ordinary operators are not automatically exempt from those two systems.

## Features and module toggles

Every new feature has its own `modules.<id>` toggle. Defaults are on except `webhooks`; update checking also needs the separate `updates.enabled: true` setting and a configured endpoint. Chat filtering is inert until rules are supplied.

| Module | Features |
| --- | --- |
| `core`, `support` | Version, reload, storage, logs, live console summary, doctor, sanitized dump, help, player summary, staff list, undo |
| `player-tools` | Game modes, fly/speed, god, heal/feed, repair, clear |
| `teleport`, `tpa` | Async teleport, back/top, requests and acceptance, saved cooldown/protection |
| `information`, `world-control` | Near/ping/list/whois/seen, day/noon/night, weather clear |
| `chat`, `private-messages`, `chat-filter` | Title announcements, broadcasts, slowmode/mutechat, PM/reply/ignore, filter actions |
| `punishments`, `banlist`, `imports` | Shared/scoped moderation, escalation, paginated lists/history, dry-run-first imports |
| `inventory`, `vanish`, `staff-tools` | Online editing, timestamped offline DB snapshots, pending slot swaps, level-based vanish, persistent freeze, durable staff kits |
| `reports`, `appeals`, `audit` | Atomic claims, report and appeal HUDs, normal-service revocations, database audit and bounded JSONL fallback |
| `grief-log` | Server-local block, explosion and chest/barrel history, inspection, filtered searches and guarded rollbacks |
| `screens` | Styled disconnect text, literal placeholders, preview and confirmed self-test |
| `anticheat`, `combat-log` | Optional anticheat controls/exemptions, default 35-second combat tag with logout death and live countdown |
| `placeholders`, `webhooks`, `updates` | Cached PlaceholderAPI data, bounded Discord notifications, optional one-shot release notice |

The HUD is infrastructure and remains available with feature modules disabled. A failed/disabled service rejects commands. Storage-dependent work fails safely instead of pretending it succeeded; existing `login-fallback: allow|deny` determines login behavior during storage failures. Choose `deny` if unavailable moderation storage must block logins.

## Compatibility status

All rows are **implemented, untested** unless explicitly marked otherwise. None is marked verified. Optional integrations are isolated and guarded when absent; API/version incompatibility logs a warning instead of intentionally stopping unrelated ADM features.

| Integration | Status / actual behavior |
| --- | --- |
| Paper 1.21.4–1.21.x | Implemented, untested; Java 21, no NMS |
| H2 / MySQL / MariaDB | Implemented, untested; schema through version 9, plain JDBC, one bounded worker |
| LuckPerms | Implemented, untested; cached primary-group weight, prefix/suffix, startup group reconciliation |
| Vault | Implemented, untested; fallback prefix/suffix/group rank only when LP is unavailable; `vault.ranks` supplies group weights, otherwise ADM tier markers |
| WorldGuard + WorldEdit | Implemented, untested; entry/exit-via-teleport checks and bypass handling; Bukkit teleport cancellation remains authoritative |
| AuthMe Reloaded | Implemented, untested against target 5.6 API; auto-vanish/freeze/staff and offline-inventory recovery wait for login; login/password commands are excluded from spy |
| Floodgate / Geyser | Implemented UUID-first compatibility, untested; recorded prefixed names allowed up to 64 characters, no paid/Mojang name lookup; UUIDs remain standard 128-bit UUIDs |
| PlaceholderAPI | Implemented, untested; cached-only expansion, no SQL in placeholder calls |
| GrimAC | Implemented, untested; opt-in `adm.grim.exempt` → `grim.exempt` bridge |
| Vulcan / Themis | Implemented, untested; opt-in `adm.vulcan.exempt` → documented `vulcan.bypass.*`, `adm.themis.exempt` → documented `themis.bypass` |
| Matrix | Plugin lifecycle controls only, untested; no exemption bridge because a vendor-confirmed bypass node was not available |
| Spartan / NoCheatPlus / AntiCheatReloaded | Lifecycle controls only, untested; vendor hot-enable/disable support is not guaranteed |
| QuizyCombatLog | Existing config integration retained, untested; discovers ADM roots/aliases and namespaced forms; preserves existing whitelist entries; Quizy's live reload may still be required |
| SuperVanish / PremiumVanish / EssentialsX | Overlap/conflict detection implemented, untested; choose one vanish system and disable conflicting ADM labels |
| CoreProtect | **Adapter not implemented:** API dependency could not be obtained. Upload its JAR in Dependencies before an API adapter can be added. ADM's database/file audit remains active |
| BetterEnderChest | Provider extension point/load ordering only; no vendor API adapter; registered offline-capable providers remain supported |
| Simple Voice Chat / BetterTeams / BetterStasis / FakeSeed | Optional load ordering/detection only; no claim of voice muting, team/stasis synchronization or seed rewriting |
| Velocity / BungeeCord | MySQL polling works without a proxy plugin. Optional `adm:sync` invalidation plus BungeeCord `Forward` messaging implemented, untested; see proxy setup below |

Do not run two combat-log punishment systems unless their combined effects are intentional. ADM's combat tag does not intercept commands. QuizyCombatLog and other plugins may impose their own restrictions; an ADM whitelist does not grant command permissions or override another plugin's separate checks.

## Commands and permissions

Staff nodes default to op, public nodes default true. Existing permission names remain supported. `/adm` can be renamed/aliased via `commands.name` and `commands.aliases`; examples use the default. Base permissions do not bypass hierarchy. Player-targeting protected actions require a strictly higher rank unless console/self/bypass applies. Offline rank/immunity uses recorded data, not a network identity lookup.

| Commands | Permission / notes |
| --- | --- |
| `/adm`, `/adm help [page]` | Clickable, permission-filtered help |
| `/adm version`, `reload`, `debug` | `adm.admin.version`, `.reload`, `.debug` |
| `/adm storage-info`, `/adm database` | `adm.admin.storage-info`, `.database`; backend/server-id/sync lag; MySQL credentials never displayed |
| `/adm doctor`, `/adm debug dump` | `adm.admin.doctor`, `.debug`; pass/warn/fail snapshot; sanitized `support/adm-*.txt` |
| `/adm info <name|UUID>` | `adm.admin.info`; recorded summary without IPs |
| `/ADM-Console` | **Console only**; online count/names queried at invocation, not cached startup counts |
| `/adm anticheat <status|on|off|refresh|exemptions|connect <plugin>>` | `adm.admin.anticheat.manage`; refresh/exemptions are Grim-specific |
| `/adm-connect <plugin>` | Deprecated alias for this release only, same permission; use `/adm anticheat connect` |
| `/adm import <vanilla|litebans|legacy-adm> [dry-run|apply]` | `adm.admin.import`; dry-run by default; legacy import safely refused |
| `/adm screen preview <ban|tempban|ipban|kick> [player]` | `adm.admin.screens`; chat preview, also available under HUD Settings |
| `/adm screen test <type>`, then same with `confirm` | `adm.admin.screens`; player-only; confirmation valid 30 seconds; kicks **yourself**, not the named target |
| `/gamemode <mode> [player]`, `/gm`, `/gmc`, `/gms`, `/gma`, `/gmsp` | `adm.mod.gamemode`, plus `.others` for others; shared cooldown |
| `/fly [player]`, `/speed <0-10> [fly|walk] [player]` | `adm.mod.fly`, `.speed`, plus corresponding `.others` |
| `/god [player]`, `/clear [player]` | `adm.admin.god`, `.clear`, plus corresponding `.others` |
| `/heal [player]`, `/feed [player]` | `adm.mod.heal`, `.feed`, plus corresponding `.others` |
| `/repair [hand|all]` | `adm.admin.repair`; `adm.admin.repair.all` for all; player-only |
| `/tp <player>`, `/tphere <player>`, `/back`, `/top` | `adm.mod.tp`, `.tphere`, `.back`, `.top`; player context |
| `/tpall`, `/tppos <x> <y> <z> [world]` | `adm.admin.tpall`, `.tppos`; player context |
| `/tpa <player>`, `/admtpa` | Public `adm.tpa.use`; default 5-second request cooldown |
| `/tpaccept [player]`, `/admtpaccept`, `/tpdeny [player]`, `/admtpdeny` | `adm.tpa.use`; requests expire after 60 seconds |
| `/tpa cooldown set <time>`, `/tpa protection [set] <time>` | `adm.admin.tpa.configure`; seconds or s/m/h, 0–86400 seconds; atomic asynchronous config save and live application |
| `/near [radius]`, `/ping [player]`, `/list` | `adm.mod.near`, `.ping`, `.list`; visible players only |
| `/whois <player>`, `/seen <player>` | `adm.admin.whois`, `.seen`; `.whois.ip` required for stored IPs |
| `/announcement <text>`, `/announce`, `/annoucement` | `adm.admin.announcement`; plain-text title/subtitle + chat, maximum 256 characters |
| `/broadcast <text>`, `/sudo <player> <text or /command>` | `adm.admin.broadcast`, `.sudo`; sudo logs no command payload |
| `/clearchat`, `/mutechat`, `/slowmode <seconds|off>` | `adm.mod.clearchat`, `.mutechat`, `.slowmode`; chat clear capped at 100 lines |
| `/msg <player> <text>`, `/tell`, `/r <text>`, `/reply`, `/ignore <player>` | Public `adm.msg`; muted senders blocked; replies/ignores session-only, ignore capped at 100; social-spy sees configured command labels |
| `/invsee <name|UUID> [edit]` | `adm.admin.invsee`; online edits require `.invsee.edit` except self; offline defaults read-only and explicit `edit` requires edit permission |
| `/endersee <name|UUID>`, `/enderedit <name|UUID>` | `adm.admin.endersee`, `.enderedit`; online provider leases, offline snapshot limits below |
| `/day [world]`, `/dat`, `/noon [world]`, `/night [world]`, `/w stop [world]` | `adm.admin.worldcontrol`; console specifies world; `/w` otherwise remains a whisper command |
| `/vanish [on|off|set LVL|help]`, `/v` | `adm.admin.vanish` + `adm.vanish.level.<n>`; see permission and sufficient level needed to see hidden staff |
| `/freeze <player>`, `/staffmode`, `/sm` | `adm.mod.freeze`, `.staffmode`; freeze blocks positional movement/velocity/teleport/interactions, preserves looking around; durable staff snapshots |
| `/staff`, `/staffchat [text]`, `/sc` | `adm.mod.staff`, `.staffchat`; staff list respects vanish |
| `/spy [commands|social]` | `adm.admin.spy.commands` / `.spy.social`; authentication commands always excluded |
| `/ban`, `/tempban`, `/ipban`, `/unban`, `/history`, `/alts` | `adm.admin.<command>`; target first; temporary commands also require duration; read lists accept page |
| `/mute`, `/tempmute`, `/unmute`, `/warn`, `/warnings`, `/clearwarnings`, `/kick` | `adm.mod.<command>`; targets/hierarchy checked; kicks require online target |
| `/banlist [bans|ipbans|mutes] [page]` | `adm.admin.banlist`; indexed SQL pagination, matching scopes; corresponding HUD page |
| `/punishments undo <player|UUID>` | `adm.admin.undo` plus normal unmute/unban rights; latest active reversible punishment |
| `/appeal <message>` | Public `adm.appeal`; active muted players only; one open appeal per punishment |
| `/appeals [page]`, `/appeals claim <id>`, `accept <id>`, `deny <id> <reason>` | `adm.mod.appeals`; claim before accepting/denying; acceptance also needs normal revocation rights and hierarchy; HUD supports the same service |
| `/report <player> <reason>`, `/reports [page]` | Public `adm.report`; staff `adm.mod.reports`, `.reports.claim`, `.reports.close`; report teleport needs `adm.mod.tp` |
| `/adm log [staff] [target] [action] [page]`, `/adm cleanup` | `adm.admin.log`, `.cleanup`; use `*` to omit filters |
| `/admgrief inspect` | `adm.admin.grief.inspect`; toggle block inspection, then left- or right-click a block |
| `/admgrief search <player\|*> <time> <radius> [page]` | `adm.admin.grief.search`; search recent events around your current position |
| `/admgrief rollback <player> <time> <radius> [confirm]` | `adm.admin.grief.rollback`; player-only, confirmation required; see safety limits below |
| `/adm-hud`, `/admhud` | `adm.hud.use` + `adm.hud.category.<id>`; service command permissions still required |

`/adm:anticheat` is no longer a command design: colons belong to Bukkit's `plugin:command` namespace. Most standalone commands still receive a normal `adm:<root>` fallback from Paper, e.g. `/adm:freeze`. Do not put colons into custom command names.

ADM roots remain hidden from ordinary players in the command list; users can execute public TPA/PM/report/appeal commands explicitly if permitted. Staff tier markers keep roots visible. This is visibility, **not** a substitute for permissions. `commands.disabled: [tpa, msg, tell]` disables individual ADM labels/aliases at registration so another plugin can own them. Labels are independent: disabling `tpa` does not disable `admtpa`; list both if desired. Restart to change registration. `w` or `weather` disables ADM's `/w stop` interception. Conflicts produce a one-time hint.

`cooldowns.<canonical-command>` is seconds; missing/0 disables the cooldown. New keys are bundled. Console has no player cooldown. TPA also has its own request interval. Permissions are described with defaults in `paper-plugin.yml`; optional plugin dependencies use Paper's `dependencies.server` equivalent of softdepend.

### Hierarchy and exemptions

`adm.mod.*`, `adm.admin.*`, `adm.*` retain their command groups. `adm.tier.mod/admin/owner` are fallback hierarchy markers; LP uses primary-group weight, Vault uses configured group weights then tiers. `adm.immune` protects targets; `adm.bypass.hierarchy` bypasses rank checks. Auto-created LP roles keep their existing vanilla/Bukkit grants and do not grant op. Do not grant bypasses to accounts used to check hierarchy.

`adm.bypass.freeze`, `adm.bypass.combatlog`, `adm.grim.exempt`, `adm.vulcan.exempt`, `adm.themis.exempt` default false and are not automatically included in staff command wildcards. `adm.bypass.chatfilter` joins standard chat bypasses. Persistent vanish across rejoin is optional and false by default; previously stored vanish is only restored if the current permissions still permit it.

## Configuration and reload

- `config-version: 1` appears in all managed YAML files. Migration adds missing keys, backs up before changing existing files and reports changed paths. It never overwrites existing owner values apart from managed version/empty server-id generation.
- `/adm reload` reads/migrates/validates off-thread and swaps one immutable snapshot. Invalid YAML, MiniMessage, duration rules, timezone/date format or filter regex retains the old running snapshot. Configuration failures omit values from logs to protect credentials. Restart notices cover modules, root aliases, disabled labels, backend and server-id.
- `language: en|it`; included Italian common messages fall back to English for untranslated keys. Customized `messages.yml` values override bundled language defaults.
- `combat-log.enabled`, `.duration-seconds` (35), `.quit-penalty` (true). Hits refresh the tag. An actionbar counts down while tags exist; no idle countdown task runs. Tagged logout directly kills and saves player data, with a persistent pending-death fallback if necessary. Natural death clears the tag. Commands are not intercepted. Explicit bypasses/config disabling still apply; other plugins can change gameplay behavior and require live compatibility checks.
- `chat-filter.words`, `.regex`, `.action: cancel|censor|warn|auto-mute`, `.mute-duration`. Simple Unicode/accent, zero-width/punctuation and common leetspeak normalization is applied. To constrain regex backtracking, expressions must be ≤128 characters, have no groups/backreferences and at most one repetition operator. Invalid reload keeps the old filter snapshot. Censor replaces the whole message with `[filtered]`; automatic punishments skip staff/immune players.
- `webhooks`: enable the module, set a Discord HTTPS webhook URL and per-action booleans under `events`. Queue 128, throttled delivery, up to three retries for network/429/5xx, bounded timeouts, no redirects. Fields contain staff/target/reason/duration/scope, with address-like text redacted and mentions disabled. Never include rendered screens. Failures do not roll back or block punishments; notifications may be dropped under pressure/shutdown.
- `updates.enabled` defaults false. Supply a GitHub latest-release API or Modrinth version-list API URL in `updates.url`. Once per start, async, no player data sent; a different returned version is a release notice, not a semantic-version ordering guarantee. `adm.admin.update` recipients are notified on join. No auto-download.
- `tab-complete.offline-names` defaults false. When enabled, a startup cache of at most 50 recent stored names is used; no SQL occurs in suggestions. Default completion only includes visible online names/fixed arguments.

### Scopes, durations, escalation, presets

No flag means `global`. Examples:

```text
/ban Steve -s survival Griefing
/tempban Steve 1w -s survival Repeated abuse
/mute Steve -w world_nether Chat abuse
/tempmute Steve 1d12h -w world Chat abuse
/warn Steve -w world Repeated spam
/ban Steve @hacking
/ban Steve --silent Investigating
```

`-s <server-id>` selects a server scope. `-w <world>` is only accepted for mutes/warnings; bans/IP bans cannot use world scope. Old rows migrate to `global`. Pre-login applies only global/matching-server bans. History/warnings/HUD rows and punishment audit include scope. World mutes use cached scope sets across world changes, not SQL in chat. Warning escalation counts uncleared warnings in the **same exact scope**; a world-scoped warning may escalate to a mute but not a ban. Clearing/revoking existing warnings/mutes/bans retains the existing target-wide command behavior.

Durations accept positive combined `s/m/h/d/w`, e.g. `30m`, `1w`, `1d12h`; no duration on permanent commands means permanent. Presets use `punishments.presets.<key>.action/duration/reason` and pass through ordinary permissions/hierarchy. Broadcasts are opt-in under `punishments.broadcasts.enabled`, configurable via `punishment.broadcast`.

**Flag ambiguity:** the requested `-s` for both silent and server scope cannot be safely distinguished when a reason follows. This release reserves `-s <id>` for server scope and uses **`--silent`** for silence. This deliberate safer choice is also in the changelog.

## Disconnect screens

These are styled multiline **text on the Minecraft disconnect screen**, not a real GUI. No resource pack is required. A custom `font` key is optional; a non-default font only renders as intended if the client already has it.

`screens.yml` defines `templates.ban/tempban/ipban/kick`, with options `show-staff-name`, `show-punishment-id`, `max-reason-length` (200), `date-format`, `timezone`, `appeal-text`, `appeal-url`, and `pre-kick.enabled/delay-ticks/sound`. Delay defaults off and is clamped to 0–60 ticks; it occurs **after** durable recording. Pending tasks clear on quit/disable and execute promptly on reload so a canceled cosmetic delay does not silently forgive a punishment. Pre-login never uses a title/sound delay.

Placeholders: `{player}` `{reason}` `{staff}` `{type}` `{duration}` `{expires}` `{remaining}` `{id}` `{scope}` `{server}` `{appeal}` `{date}`. Values are inserted literally, never parsed as MiniMessage. Remaining time is recomputed at render time. Rendering failure uses a plain denial/kick message. Pre-login, normal/HUD punishment kicks, imports and sync use this renderer. Audit/webhooks receive structured data, not screen text.

## Import guide

All imports require `adm.admin.import`, allow console, execute on the bounded DB worker and are audited. **Default is dry-run; explicitly append `apply` to write.** Preserve backups and review counts first. A stable `import_key` with a unique index provides dedupe. Imported rows carry `origin=imported`; newer target/kind rows are not overwritten. Existing/expired entries are skipped conservatively; reasons and original timestamps are retained within normal column limits.

- `vanilla`: reads server-root `banned-players.json` and `banned-ips.json`, up to 16 MiB per file / 100,000 entries. UUID/IP bans only. Examples: `/adm import vanilla`, then `/adm import vanilla apply`.
- `litebans`: **no unverified schema is assumed**. Enable `import.litebans.enabled`, configure a read-only JDBC user, `url/username/password`, a validated table/view identifier and every `columns.uuid/name/reason/staff/created/expires/id/active` mapping. `active` must select true for active source rows. Set `kind` to BAN/MUTE/WARN/IPBAN; IPBAN additionally requires `columns.ip`. Run once for each mapped kind/table. If the source has no joined name or Boolean active column, create a read-only mapped SQL view under your database administrator's control. The source connection is read-only, query timeout 10s, cap 100,000 rows. No credentials are printed. This adapter is adjustable and **not verified against a LiteBans schema**.
- `legacy-adm`: intentionally refused: no validated legacy schema/conversion contract was available. Original files are not modified/deleted. Do not rename an unknown legacy database into the active H2 file.

Import only from trusted files/databases. Mapping or source errors report failure without displaying raw JDBC messages to players. Applying an import signals normal live enforcement; MySQL peers refresh through sync.

## MySQL / MariaDB and proxy guide

```yaml
storage:
  type: mysql
  mysql:
    url: 'jdbc:mysql://db.example:3306/adm?connectTimeout=3000&socketTimeout=5000'
    username: adm
    password: 'YOUR_SECRET'
  sync-seconds: 5
  proxy-messaging: false
server-id: survival
```

Use TLS according to your DB deployment and a restricted database user with the DDL/DML rights needed for migration. Never expose the database publicly without appropriate network controls. Back up H2 stopped, or use your database's supported MySQL backup procedures. Switching `storage.type` does **not** copy an H2 database into MySQL; migration here means schema migration, not backend data transfer.

Use the same MySQL schema on each participating server and a **different stable server-id per server** (1–36 letters/digits/underscore/hyphen). The bounded single-worker queue remains 128 jobs; plain JDBC avoids an unnecessary connection pool. New migrations are idempotent and MySQL migration startup uses an advisory lock; schema version is 9.

Bans/IP bans/mutes/warnings/history are shared. Freeze, staff snapshots and offline inventory snapshot/edit tables use a server-specific suffix: restoring an inventory/location or freeze from another server could corrupt independent worlds/player stores, so those are deliberately local. Grief history uses a shared table partitioned by server ID and world UUID; it is not applied across servers. Do not change server-id after staff snapshots or grief history exist without planning their recovery. Reports/audit/appeals/preferences reside in the shared schema.

`adm_sync` records invalidate cached enforcement. Every 5 seconds by default, a coalesced poll checks its sequence and refreshes online mutes/kicks matching bans after changes. Expiry is timestamp-based; stale mutes do not outlive their expiration. Old sync rows are pruned. `/adm storage-info` and HUD Status show backend, server-id and time since the last successful poll (lag `-1` means not yet synchronized; H2 reports 0).

Optional `storage.proxy-messaging: true` registers `adm:sync` and uses the proxy's BungeeCord `Forward` support for invalidation. Enable the corresponding BungeeCord messaging support in Velocity if used. No custom proxy plugin is required for the default polling path. Messages only request an authoritative DB refresh: a message can never directly kick a player or change a punishment. Inbound refresh requests are rate-limited. Players must be connected for plugin-message transport; polling remains the fallback. Network forwarding/instant delivery is unverified.

## Block and container history — implemented, untested

Enable `modules.grief-log` (default true) and restart. Events recorded after enablement are stored in the configured ADM database; this does not import CoreProtect/Ledger records or reconstruct earlier history. Server ID and world UUID isolate each server/world. There is currently no automatic history pruning; monitor database growth and back up both the database and worlds.

```text
/admgrief inspect
/admgrief search Steve 2h 30
/admgrief search * 1d 50 2
/admgrief rollback Steve 2h 30
/admgrief rollback Steve 2h 30 confirm
```

All commands require an in-game player. Inspection toggles on/off and cancels the inspected left/right block click; it displays up to 20 recent records at that block, including the canonical location of a double chest. Search uses an exact player name or UUID (`*` for everyone), a single duration from `1s` to `30d` (`s`, `m`, `h`, `d`), a 3D radius of 1–100 blocks around the command sender and an optional page (10 records, up to page 1000). Names match the name recorded at the time; use a UUID to include name changes. Times display in UTC. Unattributed explosions use `[environment]` as the actor; TNT is attributed to its player source only when Bukkit supplies one.

Recorded events include uncancelled player block breaks/placements, block right-clicks, chest/trapped-chest/barrel opens and player-driven inventory changes, plus entity/block explosions. Container changes capture complete before/after item stacks and show a summary of up to 12 changed slots. Changes on the same container in one tick are grouped; multiple players or hopper activity in the same tick are marked ambiguous and cannot be rolled back. Other containers, signs, tile-entity data, multi-block structures, fluids, pistons, fire, mob changes, commands, plugins, and unobserved automation are **not comprehensively captured or restored**. Container destruction is inspection-only. Double chests are logged under one canonical half. Event priorities and other plugins can affect capture; no claim of full CoreProtect/Ledger coverage is made.

Rollback requires a named actor (or `[environment]`), time and radius. Run the same command with `confirm` within 30 seconds from the same block. More than 200 matching changes is rejected rather than partially applied; narrow the filters. Records are processed newest-first and skipped if a later recorded change at that position was not successfully reversed, a chunk is unloaded, the live block/container no longer matches the recorded after-state, a container has viewers, or the area changed during selection. Simple non-tile block states and matching chest/barrel snapshots can be restored; complex/tile blocks and ambiguous changes are inspection-only. Changes are applied without block physics, and the command does not load chunks or automatically save the world.

**Rollback can duplicate dropped or stolen items**: restoring blocks or chest contents cannot remove items already in player inventories, on the ground, or moved by another plugin. Secure the area and reconcile those items manually. Restore from a backup when complete item conservation, tile data or unrecorded events matter. Test first on a staging copy, especially with automation and other protection/logging plugins. Claims are persisted before replay to avoid automatically repeating a possibly applied change after a crash; a crash or an exception during replay can leave a record marked as claimed even if the world change did not complete. Review such entries, server logs and backups manually. Rollback attempts are also written to ADM's staff audit.

History is buffered on the main thread and written in batches via the bounded database worker, with a 16 MiB outstanding-data limit. Container snapshots exceeding 128 KiB each are inspection-only. Full buffers, rejected jobs and database failures can lose records; severe errors are logged and rollback is disabled for that session if writes are lost. A restart does not repair gaps. Forced shutdown can lose buffered or in-flight events, so do not treat this as a substitute for backups. Restrict database access: container snapshots contain full item metadata.

## Offline inventory limits and safety

This is snapshot access, **not** direct access to offline vanilla player data. Full 41-slot inventory (armor/offhand included) and vanilla Ender Chest are serialized on the main thread at quit/shutdown; byte arrays commit asynchronously to server-local DB tables. Players need a new snapshot captured by this release. Older YAML snapshot files are retained but not blindly restored or imported.

- `/invsee` and `/endersee` offline: detached, read-only, timestamp in the GUI title. No snapshot exists until captured; missing data gives a clear response.
- `/invsee <target> edit` and `/enderedit` offline: exclusive pending **slot swaps within the selected inventory**. Click two slots. No snapshot item may be withdrawn into the editor's inventory; staff items are not deposited. This intentionally narrower editor avoids unsafe cross-player escrow/duplicate items. Online editing retains normal live transfers and self-editing.
- Pending edits compare the affected live slots against their recorded before state on next authenticated join. Any conflicting swap rejects the whole related batch and notifies staff, rather than applying half of a move. Already-applied batches are recognized on retry. Item changes save to player data before pending-row deletion; exact pending data/version must match for deletion. DB/decoder failures retain the pending record and deny/restrict recovery instead of overwriting blindly.
- Slot changes and apply/conflict outcomes go through normal audit. Database queuing/shutdown is bounded. No promise of correctness is made against another plugin that writes player inventories outside the provider/locking contract; validate third-party inventory plugins on staging.

## PlaceholderAPI

`%adm_warnings%`, `%adm_muted%`, `%adm_vanished%`, `%adm_frozen%`, `%adm_staffmode%`, `%adm_banned_total%`. Player values are online cached snapshots refreshed once a second; warning counts and banned total refresh around every 30 seconds. Calls perform **no SQL** or network access. Offline/uncached player placeholders may be empty. Counts are informational cached totals; enforcement still uses the punishment service and scope checks.

## Troubleshooting / FAQ

- **Version shows `${version}`:** metadata now has literal `1.1.0-rc1`; manifest and application version also match. Replace the running JAR and restart. The banner has version/server/module/online/backend/queue/server-id/sync/JVM-memory info; memory is whole-JVM, not ADM-only.
- **A command is missing:** check `/adm doctor`, module toggles, `commands.disabled`, staff tier visibility and startup registration errors. Another plugin can own an unqualified label; use its intended owner or an available namespaced/ADM fallback. Permission denial is not a registration failure.
- **Freeze appears ineffective:** test a non-exempt lower-rank account. Equal/higher rank, immunity and explicitly granted `adm.bypass.freeze` are deliberate denials. Freeze persists in local storage; AuthMe users are enforced after login. Look rotation is allowed, positional movement is not.
- **JDBC missing/storage failed:** check the clear driver/library-loader message, Maven Central access, file permissions or DB reachability. `/adm doctor` and `/adm storage-info` expose no password. Restart after fixing a failed startup backend/module; no unverified automatic reconnection guarantee is made.
- **Combat commands blocked:** ADM itself does not block them. Check QuizyCombatLog/freeze/another plugin's restrictions. Do not assume YAML indentation changes force a third-party plugin to reload its in-memory settings.
- **Offline data differs from live data:** edits are rejected instead of overwriting. Staff-mode restoration takes priority; a protected player's pending offline edits are deferred until a later unprotected login.
- **Need support:** generate `/adm debug dump`. It contains explicit health/module/integration/conflict details, not config contents, JDBC URLs/passwords, IPs, player lists or inventory data. Do not upload an entire unsanitized database/config.
- **Performance claims:** optimizations are bounded queues, cached rendering/lookups, coalesced sync/saves, conditional tasks and off-thread I/O. No measured RAM or TPS reduction is claimed without a benchmark.

---

## Developer reference — architecture and threading

Public services remain in `com.tecnor.adm.api`. Recompile API consumers for this release candidate. `FeatureService` now has optional `coreCommands` for `/adm` routing; standalone `CommandSpec` roots keep their existing executors/aliases. Services own module/permission/hierarchy/cooldown checks. Gameplay and permission/hierarchy access, Bukkit item serialization and restoration stay on the main thread. DB workers receive plain data. Async pre-login waits are bounded; normal chat checks use cached punishment data and never run SQL.

`Storage.submit((Connection) -> T)` returns a future, confines the JDBC connection to one worker and counts module-scoped pending jobs via `ScopedStorage`. Never nest a `transaction` inside an existing transaction. Connection helpers restore auto-commit and retain the original error if rollback/cleanup fails. H2 uses a 2 MiB engine cache and durable writes; DB queue is 128 jobs, reload/config/support queue 64. Rejected work reports failure rather than running SQL/I/O on the server thread. Runtime DB error logs contain error classes, not credentials.

Shutdown stops admission, restores temporary staff state, closes views/leases, cancels tasks and drains DB/file/reload workers within the existing shared five-second waiting budget. Durable snapshots survive failed restore; webhook delivery is best-effort and canceled, not allowed to delay punishments or shutdown indefinitely. Inventory polling runs every 10 ticks only with live invsee sessions; vanish polling only while someone is hidden; combat countdown only while tags exist; HUD Status has one optional viewer-driven refresh task.

### HUD screens and buttons API

HUD categories remain player/teleport/inventory/chat/vanish/server/settings/moderation/punishments/reports/logs/integrations/status, gated by `adm.hud.category.<id>`. Home additionally exposes banlist/appeals pages. Back/Home/Close, target selection, search, private input timeout and destructive confirmations remain. Status displays registration, listeners, permission availability, latency, queue load and bounded errors. No HUD grants its underlying command permissions.

```kotlin
val registry = requireNotNull(server.servicesManager.load(com.tecnor.adm.api.HudRegistry::class.java))
registry.register(this, "example") {
    object : com.tecnor.adm.hud.HudScreen {
        override val id = "example"
        override val title = "Example"
        override fun buttons(manager: com.tecnor.adm.hud.HudManager,
            session: com.tecnor.adm.hud.HudSession, viewer: org.bukkit.entity.Player) = listOf(
            com.tecnor.adm.hud.HudButton(10, "hello", "Hello", permission = "example.use") { _, _, player, _ ->
                player.sendMessage("Hello")
            }
        )
    }
}
```

Register on the server thread with shared ADM API classes, never copied/shaded classes. `registry.addButton(owner, screen, button)` adds a button; `unregisterAll(owner)` cleans up. `HudManager.navigate` pushes navigation history; `refresh` skips unchanged slots; `load(session, work, apply)` queues plain SQL and applies UI results only to the active session on the main thread. Use guarded services in callbacks. Closing/reload/quit/provider removal cancels late UI updates. Preferences save asynchronously; confirmations for destructive actions cannot be disabled.

### File audit and sink API

`AuditSink.record(AuditEvent)` accepts UUIDs/strings/Instants, not live Bukkit objects. Retrieve the highest-priority sink through `ServicesManager`; ADM's database sink is infrastructure, independent of inventory module enablement. A replacement sink must preserve desired fan-out behavior; it can bypass ADM's built-in webhook observer if it replaces the default.

`audit.file-secondary` writes JSONL in addition to DB; DB failure falls back to JSONL. File queue is bounded by 4096 records and 8 MiB, rotates by UTC date or configured size (default 10 MiB), prunes by retention (default 90 days), and reports dropped writes. `/adm cleanup` prunes old audit and closed reports, not punishment history/open reports. Inventory audit stores slot/material/amount/serialization fingerprints, not item payloads. Protect database/audit access: ordinary audit/administrative records may contain sensitive player information even though webhooks/support dumps do not.

### Ender Chest provider guide

All provider calls are server-thread-only. Declare ADM as an optional/required dependency loaded before your provider and share its API classpath. Retrieve the registry after ADM's inventory module enables:

```kotlin
val registry = requireNotNull(server.servicesManager.load(com.tecnor.adm.api.EnderChestProviderRegistry::class.java))
registry.register(this, provider)
```

```kotlin
interface EnderChestProvider {
    val id: String
    val priority: Int // higher wins, default 0
    val supportsOffline: Boolean
    fun supports(target: java.util.UUID): Boolean
    fun open(target: java.util.UUID, editable: Boolean): EnderChestLease
}
interface EnderChestLease : AutoCloseable {
    val inventory: org.bukkit.inventory.Inventory
    fun flush()
    override fun close()
}
```

IDs are unique lowercase identifiers. Registry ownership is enforced; `unregister(owner,id)` closes ADM views before removal; unregister explicitly before your backend shuts down. Inventories must be 9–54 slots, multiples of nine. Editable leases must exclude both ADM and external competing writers, including offline-to-online transitions. Read leases are copied and closed immediately. Prefer authoritative live inventory; buffered `flush` must be synchronous/atomic, not a deferred stale save. `close` releases the lock and must tolerate partial acquisition. UUIDs identify targets. Do not mutate retained inventories after closing a lease.

#### Example offline-capable test provider (not installed/enabled)

This separate test plugin owns only its own in-memory chest, **not vanilla offline data**. Data vanishes when the test plugin/server stops. Replace the UUID on a staging server; a production provider supplies authoritative storage and locking.

```kotlin
class MemoryTestProvider(private val targets: Set<java.util.UUID>) : com.tecnor.adm.api.EnderChestProvider {
    override val id = "memory-test"
    override val priority = 100
    override val supportsOffline = true
    private val chests = mutableMapOf<java.util.UUID, org.bukkit.inventory.Inventory>()
    private val editing = mutableSetOf<java.util.UUID>()
    override fun supports(target: java.util.UUID) = target in targets
    override fun open(target: java.util.UUID, editable: Boolean): com.tecnor.adm.api.EnderChestLease {
        check(org.bukkit.Bukkit.isPrimaryThread())
        require(supports(target))
        check(target !in editing)
        val chest = chests.getOrPut(target) {
            org.bukkit.Bukkit.createInventory(null, 27).also { it.setItem(0, org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND, 8)) }
        }
        if (editable) editing.add(target)
        return object : com.tecnor.adm.api.EnderChestLease {
            override val inventory = chest
            override fun flush() = Unit
            override fun close() { if (editable) editing.remove(target) }
        }
    }
}
```

Register `MemoryTestProvider(setOf(UUID.fromString("00000000-0000-0000-0000-000000000001")))` from your test plugin's `onEnable`, and unregister in `onDisable`. Test descriptor dependency:

```yaml
name: TestEnder
version: '1.0'
main: example.TestEnderPlugin
api-version: '1.21'
dependencies:
  server:
    ADM: {load: BEFORE, required: true, join-classpath: true}
```

## Manual test checklist — NOT RUN

JUnit sources were added for duration parsing/overflow, escalation thresholds, hierarchy tiers, scopes, vanilla import parsing and literal screen rendering/remaining time. They are **implemented, untested**. The following is a release validation plan, not a report of executed tests:

1. Compile the project and run the configured JUnit suite in a test-capable environment. Validate Java/Kotlin/loader dependencies and API signatures before deployment.
2. Start minimum Paper 1.21.4 and the latest supported 1.21.x, with and without optional plugins; check clean Spigot/Folia/old-version refusal and no leaked workers. Confirm literal 1.1.0-rc1 in descriptor/banner/manifest/`/adm version`.
3. Migrate old H2/schema-4 and fresh H2/MySQL/MariaDB databases twice; verify schema 9, indexes, generated keys, local recovery isolation, startup JDBC self-check and no credential logging. Try two simultaneous MySQL server starts and interrupted DDL.
4. Start/reload older customized YAML files; check backups/missing-key reports and preserved values. Invalid YAML/regex/MiniMessage/timezone/date format retains the old snapshot. Check English/Italian fallback and custom message priority.
5. Verify LP roles/weights/inheritance and no user assignment; compare strict hierarchy, immunity, console/self/bypass and live LP recalculation. Test Vault fallback and custom group weights. Check all permission defaults and wildcard grants with non-op accounts.
6. Check every root/alias, `/adm anticheat` routing and deprecated alias, permission-filtered/clickable help, console-only `/ADM-Console` with live joins/quits. Verify normal-player hidden roots, Essentials conflicts, every disabled primary/alias, weather interception disabling, module-off guards and completion visibility/caps.
7. Test every game-mode shortcut, fly/speed restoration, god, heal/feed, repair hand/all including armor/offhand, clear, invalid inputs, `.others`, console and shared cooldowns.
8. Test teleports/back/top/tppos/tpall, invalid worlds/coordinates, WorldGuard entry/exit, canceled/failed async teleports. After a denied TPA, retry successfully; verify no stuck pending flag. Save TPA settings and reload/restart; check 5s cooldown/15s protection defaults.
9. Verify all four screens via preview and confirmed self-test; test normal bans/tempbans/IP bans/kicks, HUD actions, pre-login, imports and sync. Inject MiniMessage-like reason text, malformed/missing templates, formatting failure, long reason, expired remaining time, hidden staff/ID, appeal text, custom font and plain fallback. Check pre-kick delay bounds/quit/reload/disable.
10. Test global/server/world scopes, pre-login server matching and world mute transitions, overlapping mute scopes/expiry/revocation, same-scope escalation and no world-ban escalation. Test presets, `--silent`, broadcasts and undo with hierarchy/permissions.
11. Use two servers with shared MySQL: bans/IP bans/mutes/warnings/history/unbans propagate, online cached mutes refresh, freeze/staff snapshots remain local. Test polling lag, DB outage, queue pressure, optional BungeeCord/Velocity forwarding and disconnected/no-player transport fallback; forged messages cannot authorize effects.
12. Dry-run/apply/repeat vanilla and each explicitly mapped LiteBans kind, malformed/missing files/UUIDs/dates, readonly failures, caps, duplicates/newer rows, preservation of timestamps/reasons and imported markers. Verify legacy import refuses safely and imports trigger matching live screens.
13. Capture full offline inventory/armor/offhand/ender snapshots, view timestamps, swap slots, reconnect and inspect exact counts. Change live before slots and verify conflict rejection/notice/audit. Retry after crash between player save and pending-row deletion; test DB failures/queue rejection and target login during staff editing. Old YAML snapshots must not overwrite live data.
14. Online invsee/ender editing: read-only cancellation of every click/drag/creative/shift/hotbar/offhand/collection path, self-edit, simultaneous staff, stale slots, target death/quit, cursor close behavior, provider unregister and reload/disable; verify no lost/duplicate items. Run the separate provider example only on staging.
15. Freeze positional movement within a block, jumping, knockback, vehicle/teleport, interactions, inventories, projectile damage, whitelist commands, looking around, rejoin and persistence failure rollback. Confirm explicit bypass/hierarchy denials and idle actionbar cleanup.
16. Combat-tag both melee/projectile participants, refresh 35s at each hit, count down live to zero, log out/rejoin before expiry, natural death, bypass/config toggles, pending-death persistence, shutdown and interaction with staff mode/other combat plugins. Verify all vanilla/third-party commands remain usable unless another system blocks them.
17. Test vanish levels/entity/tab visibility, fake messages, pickup/target protection, new viewer joins, on-join off, persistent vanish off/on and permission loss. With AuthMe, verify no staff recovery/auto-vanish/freeze before successful authentication; test credential secrecy in all spy modes.
18. Reports and appeals: race claims from two staff/servers, missing/already-claimed IDs, accept normal-service hierarchy/revocation, deny reasons, final DB failure/crash reconciliation, pagination, one-open-appeal behavior, and every GUI extraction path.
19. PM/reply/ignore/cooldowns, muted senders, invisible targets, social spy/credential exclusions, logout cleanup. Chat normalization, every action, staff alerts, regex rejection/old snapshot, staff/immune skipping and auto-punishment durability.
20. PlaceholderAPI calls from normal/async consumers with no SQL, cache refresh/quit cleanup; webhook per-action fields/redaction/mentions, 429/retry/timeouts/full queue/disable with no moderation interference. Optional update requests send no player data and never auto-download.
21. Audit DB/file fallback, JSONL rotation/retention/full queues, no rendered screen payload, SQL pagination with 500+ rows, cleanup preserving punishment/open-report history, failure rate-limiting and sanitized support dumps. Run doctor with healthy/degraded/missing integrations and invalid/failed config states.
22. HUD categories/target selection/permissions, confirmations, cancellation/timeout/loading, offline UUID selection, banlist/appeals/Settings screens, preference persistence, status cache/live task and non-destructive status checks. No late results reopen closed views.
23. Measure tick time, DB queue latency and heap under realistic player/edit/chat/sync loads. Quit/rejoin/reload/disable repeatedly and check all caches/tasks. Confirm the shared five-second shutdown budget and durable recovery under forced failure. **No performance figures are claimed until measured.**
24. Test grief history in a staging copy: block break/place/explosion, single/double chest and barrel transfers, same-tick players/hoppers, canceled events, UUID/name/time/radius/page filtering and server/world isolation. Roll back matching, conflicting, unloaded, tile-entity and already-claimed changes; test permissions, confirmation expiry, 200-record cap, database rejection, shutdown/crash and manual item reconciliation.