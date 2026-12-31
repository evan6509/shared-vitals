# Development

## Branches

- `codex/development`: normal development by you and Codex. This is the checked-out branch.
- `main`: changes you have chosen to release. Nothing merges automatically.

To switch back to development:

```sh
git switch codex/development
```

When you choose to release, merge `codex/development` into `main` through a GitHub
pull request, or merge locally and push `main`. The workflow does not merge for you.
The GitHub repository is `evan6509/shared-vitals`.

## Local checks

Use JDK 25 and Python 3.10 or later. The default target is Minecraft 26.2.
Select Minecraft 26.3 with `-Pminecraft_version=26.3`. Each target selects
its own Loom, Fabric Loader, and Fabric API pins from `gradle.properties` and writes
to its own output directory. Use these commands to compile production and
GameTest classes, build the installable JARs, and check their metadata without
starting Minecraft.

```sh
./gradlew --no-daemon --max-workers=2 clean build gametestClasses
./gradlew --no-daemon --max-workers=2 -Pminecraft_version=26.3 clean build gametestClasses
./gradlew -p server-plugin --no-daemon --max-workers=1 build
python3 -m unittest discover -s tests -v
python3 scripts/verify_jar.py build/libs/shared-vitals-0.1.0+mc26.2.jar 0.1.0+mc26.2
python3 scripts/verify_jar.py out/mc26.3/libs/shared-vitals-0.1.0+mc26.3.jar 0.1.0+mc26.3
```

`./gradlew --no-daemon --max-workers=2 runGametest` starts a headless Minecraft
server with the actual mod and mixins. Add `-Pminecraft_version=26.3` to select
the 26.3 GameTests.
The suite covers shared damage/healing, same-tick hits, armor/absorption, food and
exhaustion, regeneration/starvation timing, joins, mode changes, totems, shared
death, real player respawns, dimensions, maximum health, and saved-data disk
reloads. The report paths are `build/gametest-results.xml` for 26.2 and
`out/mc26.3/gametest-results.xml` for 26.3. Use
`python3 scripts/verify_gametest_report.py <report-path>` to verify that the report
contains the core gameplay cases. Test code is excluded from the installable mod JAR.

The disk tests use temporary directories and cover Peaceful saturation above 20,
the timing of infinite effects, and deaths deferred during End credits. Other
cases reconnect the same UUID with stale values, count each death in a lethal
three-player hit, and tick a dead teammate after the next life begins.

Hurt feedback tests inspect outbound vanilla damage-event and camera-animation
packets, including cross-dimension delivery, excluded game modes, absorption,
rejected hits, and ordinary health synchronization. They also check that feedback
does not apply extra damage, damage teammate armor, or grant damage immunity.
Absorption is consumed once by the actual hit. In two-client playtesting, check
the red flash, hurt sound, and camera flinch on both clients and when observing
a teammate. Physical knockback applies
only to the actual victim.

Absorption and all status effects are persisted shared state. Test golden apples, absorption-only hits,
spillover into health, same-tick hits, stronger/hidden absorption effects, milk,
expiration, cross-dimension joins, mode changes, death/respawn, and saved-data
reloads. Joining or restoring an absorption effect must not refill consumed hearts.

All participants reference one instance of each status effect. Only the first
living participant ticks it, once per server tick; others receive its vanilla
attributes, particles, icon, amplifier, and remaining duration. Regression tests
check native icon/removal packets, three-player regeneration/poison/wither/hunger
rates, normal speed/fire-resistance behavior, hidden effect downgrades, and
join/leader/creative-mode transitions. Tick-dependent effect logic uses the same
participant's vanilla context as shared food. For direct repeated player-tick
tests, call the state's server-start tick between simulated ticks.

Review regression coverage checks equal private/group effects after reload and
game-mode rejoining, actual speed/strength/absorption modifiers and update packets
after upgrades/hidden downgrades, and absorption backed by remaining base capacity
after explicit removal, milk, or natural expiration. Temporary absorption capacity
must disappear on expiration even when the tick leader has a capacity modifier.
Food tests also cover regeneration when a teammate lowers the shared health cap.
In both Minecraft versions,
`forceAddEffect` replaces the mapped instance and refreshes existing modifiers;
the tests protect those assumptions without removing and restarting effects.

Linked Hardcore coverage checks automatic detection, explicit overrides, permissions, configuration
persistence/failure handling, original-death-only handling, totems, late arrivals,
proxy respawns, ended-run persistence, fresh-world initialization, and migration
of existing saved data. The mode is stored per backend in
`config/shared-vitals.json`; the ended-run flag is stored with the world's pool.
For an ended backend being converted to standalone, stop it, disable integration
in `config/shared-vitals.json`, and restart without the companion. An operator can
then run `/sharedvitals recoverstandalone` to replace the ended pool with a fresh
standalone pool in the same world. Return intended participants to survival or
adventure. The command is available only for an ended world with integration
disabled.

Supply a matching Linked Hardcore Fabric JAR to exercise the real wait and
countdown hooks. Tests reject legacy `PLAYER_DIED` frames, validate the generation on `WORLD_PLAYER_DIED`, and
check for exactly one report naming the original victim, even after respawn.
Use `--linked` when verifying this report. A standalone report omits the five
companion tests and fails this stricter check. The suite covers command and
startup activation with a pending standalone death. The affected player waits
in spectator and generates no death report in the linked run. The tests also
check the client game-mode packets and activation before any standalone respawn.

```sh
./gradlew --no-daemon --max-workers=2 -Pminecraft_version=26.3 runGametest \
  -PlinkedHardcoreJar=/absolute/path/to/linked-hardcore/fabric-mod/build/26.3/libs/fabric-mod-mc26.3-0.1.42.jar
python3 scripts/verify_gametest_report.py --linked out/mc26.3/gametest-results.xml
```

On 26.2, override the standalone Fabric API pin to meet the companion minimum.
Both targets require the durable death API. The suite checks the outbox before
the companion listener runs.

```sh
./gradlew --no-daemon --max-workers=2 runGametest \
  -Pfabric_version=0.156.0+26.2 \
  -PlinkedHardcoreJar=/absolute/path/to/linked-hardcore/fabric-mod/build/libs/fabric-mod-0.1.42.jar
python3 scripts/verify_gametest_report.py --linked build/gametest-results.xml
```

The companion JAR is a test runtime dependency only. The build checks its path
and the integration tests require Fabric to load `linkedhardcore`. For fresh linked
GameTests the build supplies a test server ID under the target GameTest directory.
An existing companion config is left untouched.
The optional transfer mixin targets Linked Hardcore's
`TransferCountdown.waitForServer(MinecraftServer)` and
`TransferCountdown.start(MinecraftServer)`. No protocol opcodes or proxy state
files are modified.

For the selector smoke test, use a clean disposable project copy. Put the
matching Manhunt and Death Swap JARs in `build/gametest/mods` and write
`{"modifier":"sharedvitals"}` to `build/gametest/config/linkedhardcore/modifier.json`.
Add `-PmodifierTest=sharedvitals` to the companion command above. Repeat with
a new fixture and matching assignment and property for `none`, `manhunt` and
`deathswap`. Omitting the assignment tests the multi-modifier default of `none`.
This selects a separate GameTest entrypoint. For 26.3 use `out/mc26.3` instead
of `build`, set `-Pminecraft_version=26.3` and drop the 26.2 Fabric API override.

For full deployment validation, install matching mods on every backend, select
`/linkedhardcore modifier sharedvitals`, and connect two real clients through Velocity.
Check one death count, spectator/countdown behavior, fresh-world health/food,
reconnects during waiting, proxy/backend restart recovery, and a second death
after rotating back to a reset backend. The companion GameTests exercise its
backend classes; they do not run a real proxy or Docker reset loop.

Before releasing gameplay changes, also test with two real clients: take damage
and eat on either client, sprint together, change dimensions, use a totem, die,
respawn at different times, reconnect, and restart the server. Check both HUDs,
death screens, inventory drops/`keepInventory`, and hardcore behavior. Headless
tests do not establish client behavior or compatibility with other mods.

## Automated releases

`.github/workflows/ci.yml` checks development pushes and pull requests targeting
`main` or `codex/development`. Its 26.2 and 26.3 jobs each build the target,
run headless standalone GameTests, and verify the gameplay report and installable JAR.
The aggregate check also requires the Java 25 server plugin build, including the
Spigot loader tests and the Spigot, Paper, Purpur and Folia suites on both targets.
Keep LinkedHardcoreCompat in production sources. The archive check requires it
and rejects GameTest classes, including selector fixtures and nested types.

Both workflows also require `.github/workflows/linked-hardcore.yml`. It builds
a pinned companion revision per target and checks the linked GameTest reports
in separate jobs with read-only permissions. The server plugin also runs its
packaged API, plugin loader and region scheduler tests on CI and release builds.
See [the server plugin guide](../server-plugin/README.md) for the local commands.

`.github/workflows/release.yml` runs on pushes to `main` only. Once both targets
pass the same build and gameplay checks, it creates a draft, uploads the assets,
downloads them to verify their checksums, and publishes the release. A failed upload or verification
leaves a draft that can be retried by rerunning the same workflow.

Release versions are `0.1.<release workflow run number>`, beginning with `0.1.1`.
Reruns keep the same version. Each Fabric JAR's metadata includes its target suffix.
The local version defaults to `0.1.0`; CI overrides it with `SHARED_VITALS_VERSION`.
The workflow never commits version bumps or changelogs back to either branch.

Each release includes:

- `shared-vitals-<version>+mc26.2.jar`
- `shared-vitals-<version>+mc26.3.jar`
- `shared-vitals-server.jar` for both plugin targets
- `CHANGELOG.md`, also shown in the release description
- `SHA256SUMS` for all three JARs and the changelog

The changelog lists non-merge commit subjects since the newest published release
that is an ancestor of the released commit. The first release includes all commits.
Use clear commit subjects and pull request squash titles so the bullets explain
what changed. Merge commits are omitted because their constituent commits are listed.

Publication uses the repository's automatic `GITHUB_TOKEN` with `contents: write`.
No personal access token is needed. The release always targets the triggering
commit, even if `main` moves while the build runs.

The `origin` remote points to `https://github.com/evan6509/shared-vitals.git`.
Development work stays on `codex/development` until you choose to release it.
