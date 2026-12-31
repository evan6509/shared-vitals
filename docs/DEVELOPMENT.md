# Development

## Branches

- `codex/development`: normal development by you and Codex.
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
Select another release with `-Pminecraft_version=<version>`. Each target has
its own Loom, Fabric Loader, and Fabric API pins in `gradle.properties` and
its own output directory. The 26.4 and 26.4.1 builds use Loom 1.20.2, which
handles Mojang's LWJGL version suffix and requires Gradle 9.9 or newer.
Use the wrapper to compile production and GameTest classes, build the installable
JARs, and check their metadata without starting Minecraft.

```sh
set -e
python3 -m unittest discover -s tests -v
for target in 26.2 26.3 26.4 26.4.1; do
  dir="out/mc$target"
  if [ "$target" = 26.2 ]; then dir=build; fi
  ./gradlew --no-daemon --max-workers=2 -Pminecraft_version="$target" clean build gametestClasses
  version="${SHARED_VITALS_VERSION:-0.1.0}+mc$target"
  python3 scripts/verify_jar.py "$dir/libs/shared-vitals-$version.jar" "$version"
done
```

This example runs the headless server with the mod and mixins on Minecraft 26.4.1.

```sh
./gradlew --no-daemon --max-workers=2 -Pminecraft_version=26.4.1 runGametest
python3 scripts/verify_gametest_report.py out/mc26.4.1/gametest-results.xml
```

The suite covers shared damage/healing, same-tick hits, armor/absorption, food and
exhaustion, regeneration/starvation timing, joins, mode changes, totems, shared
death, real player respawns, dimensions, maximum health, and saved-data disk
reloads. The report paths are `build/gametest-results.xml` for 26.2 and
`out/mc<version>/gametest-results.xml` for later targets. Test code is excluded
from the installable mod JAR.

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
On each target, the tests check that `forceAddEffect` replaces the mapped
instance and refreshes existing modifiers without restarting effects.

## Linked Hardcore checks

Linked Hardcore coverage checks the opt-in command and permissions, configuration
persistence/failure handling, original-death-only handling, totems, late arrivals,
proxy respawns, ended-run persistence, fresh-world initialization, and migration
of existing saved data. On current companions the proxy chooses `sharedvitals`
for the run. Older companions use the local option in `config/shared-vitals.json`.
The ended-run flag is stored with the world's pool.
For an ended backend being converted to standalone, stop it, disable integration
in `config/shared-vitals.json`, and restart without the companion. An operator can
then run `/sharedvitals recoverstandalone` to replace the ended pool with a fresh
standalone pool in the same world. Return intended participants to survival or
adventure. The command is available only for an ended world with integration
disabled.

The [compatibility workflow](../.github/workflows/linked-hardcore.yml) tests two
Linked Hardcore revisions on every Minecraft target.

| Checkout | Linked Hardcore commit | Coverage |
| --- | --- | --- |
| `companion` | [`ee85187`](https://github.com/evan6509/linked-hardcore/commit/ee85187fdadc083777631da3a35f68ba47dd6fef) | Protocol 5 assignments, modifier selection and scoped transfers |
| `legacy` | [`ebcc2c1`](https://github.com/evan6509/linked-hardcore/commit/ebcc2c180ee2ba038e4bb61f82958556d5b5bbe9) | Backend opt-in and the original countdown API |

Run `./gradlew --max-workers=2 -Pminecraft_version=26.4.1 -Pmod_version=0.1.42 :fabric-mod:jar`
in each checkout. Substitute your target throughout.

### Proxy-selected runs

Use the `companion` revision. Each case starts a fresh headless backend
with a matching generation, run and assignment. Embedded players skip the network
login query, so the fixture calls the companion's admission check before joining.
The companion persists the first
death, so the cases must start separately. `death` checks sharing, the original
victim report and spectator respawn. `wait` and `direct` exercise both accepted
transfer paths, stale requests, wrong tokens and the ready packet's UUID.
`none` verifies that a saved local opt-in cannot enable sharing in another mode.

```bash
set -e
target=26.4.1
jar="/absolute/path/to/companion/fabric-mod/build/$target/libs/fabric-mod-mc$target-0.1.42.jar"
report="out/mc$target/gametest-results.xml"
gradle_args=(--no-daemon --max-workers=2 -Pminecraft_version="$target")
if [[ "$target" == 26.2 ]]; then
  jar=/absolute/path/to/companion/fabric-mod/build/libs/fabric-mod-0.1.42.jar
  report=build/gametest-results.xml
  gradle_args+=(-Pfabric_version=0.156.0+26.2)
fi
for scenario in death wait direct none; do
  rm -f "$report"
  ./gradlew "${gradle_args[@]}" -PlinkedHardcoreJar="$jar" -PlinkedScenario="$scenario" runGametest
  python3 scripts/verify_gametest_report.py --scenario "$scenario" "$report"
done
```

### Legacy companions

Use the workflow's `legacy` revision for the original suite. Tests decode
both `PLAYER_DIED` and `WORLD_PLAYER_DIED` and
check for exactly one report naming the original victim, even after respawn.
Use `--linked` when verifying this report. A standalone report omits the four
companion tests and fails this stricter check. The suite covers command and
startup activation with a pending standalone death. The affected player waits
in spectator and generates no death report in the linked run. The tests also
check the client game-mode packets and activation before any standalone respawn.

For 26.3, 26.4, or 26.4.1, set `target` to match the companion build.
These examples use the same companion version as CI.

```sh
target=26.4.1
./gradlew --no-daemon --max-workers=2 -Pminecraft_version="$target" runGametest \
  -PlinkedHardcoreJar="/absolute/path/to/linked-hardcore/fabric-mod/build/$target/libs/fabric-mod-mc$target-0.1.42.jar"
python3 scripts/verify_gametest_report.py --linked "out/mc$target/gametest-results.xml"
```

On 26.2, override the standalone Fabric API pin to meet the companion minimum.

```sh
./gradlew --no-daemon --max-workers=2 runGametest \
  -Pfabric_version=0.156.0+26.2 \
  -PlinkedHardcoreJar=/absolute/path/to/linked-hardcore/fabric-mod/build/libs/fabric-mod-0.1.42.jar
python3 scripts/verify_gametest_report.py --linked build/gametest-results.xml
```

The companion JAR is a test runtime dependency only. The build checks its path
and the integration tests require Fabric to load `linkedhardcore`.
The optional transfer mixin runs at the calls to `spectateAll` in
`TransferCountdown.waitForServer` and `start`. This covers both the legacy and
UUID-scoped versions of `start` after the companion validates the request.

For full deployment validation, install both mods on every backend, select
`sharedvitals` on Velocity (or enable the legacy mode on each backend), and
connect two real clients through Velocity.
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
`main` or `codex/development`. Each Minecraft job builds its target, runs
headless standalone GameTests, and verifies the gameplay report and installable JAR.

CI and release builds both require `.github/workflows/linked-hardcore.yml`.
It builds both pinned companion revisions for 26.2, 26.3, 26.4, and 26.4.1 and
checks the linked GameTest reports in separate jobs with read-only permissions.

`.github/workflows/release.yml` runs on pushes to `main` only. Once all targets
pass the same build and gameplay checks, it creates a draft, uploads the assets,
downloads them to verify their checksums, and publishes the release. A failed upload or verification
leaves a draft that can be retried by rerunning the same workflow.

Release versions are `0.1.<release workflow run number>`, beginning with `0.1.1`.
Reruns keep the same version. Each JAR's metadata includes its target suffix.
The local version defaults to `0.1.0`; CI overrides it with `SHARED_VITALS_VERSION`.
The workflow never commits version bumps or changelogs back to either branch.

Each release includes:

- `shared-vitals-<version>+mc26.2.jar`
- `shared-vitals-<version>+mc26.3.jar`
- `shared-vitals-<version>+mc26.4.jar`
- `shared-vitals-<version>+mc26.4.1.jar`
- `CHANGELOG.md`, also shown in the release description
- `SHA256SUMS` for all four JARs and the changelog

The changelog lists non-merge commit subjects since the newest published release
that is an ancestor of the released commit. The first release includes all commits.
Use clear commit subjects and pull request squash titles so the bullets explain
what changed. Merge commits are omitted because their constituent commits are listed.

Publication uses the repository's automatic `GITHUB_TOKEN` with `contents: write`.
No personal access token is needed. The release always targets the triggering
commit, even if `main` moves while the build runs.

The `origin` remote points to `https://github.com/evan6509/shared-vitals.git`.
Development work stays on `codex/development` until you choose to release it.
