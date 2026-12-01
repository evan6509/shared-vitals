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
python3 -m unittest discover -s tests -v
python3 scripts/verify_jar.py build/libs/shared-vitals-0.1.0+mc26.2.jar 0.1.0+mc26.2
python3 scripts/verify_jar.py out/mc26.3/libs/shared-vitals-0.1.0+mc26.3.jar 0.1.0+mc26.3
```

`./gradlew --no-daemon --max-workers=2 runGametest` starts a headless Minecraft
server with the actual mod and mixins. Add `-Pminecraft_version=26.3` to select
the 26.3 GameTests. The 26.3 runtime and GameTests have yet to be exercised.
The suite covers shared damage/healing, same-tick hits, armor/absorption, food and
exhaustion, regeneration/starvation timing, joins, mode changes, totems, shared
death, real player respawns, dimensions, maximum health, and saved-data disk
reloads. The report paths are `build/gametest-results.xml` for 26.2 and
`out/mc26.3/gametest-results.xml` for 26.3. Test code is excluded from the
installable mod JAR.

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
after explicit removal, milk, or natural expiration. In both Minecraft versions,
`forceAddEffect` replaces the mapped instance and refreshes existing modifiers;
the tests protect those assumptions without removing and restarting effects.

Linked Hardcore coverage checks the opt-in command and permissions, configuration
persistence/failure handling, original-death-only handling, totems, late arrivals,
proxy respawns, ended-run persistence, fresh-world initialization, and migration
of existing saved data. The mode is stored per backend in
`config/shared-vitals.json`; the ended-run flag is stored with the world's pool.

Linked Hardcore compatibility is unverified on 26.3. To load the real Linked
Hardcore mod on 26.2 and exercise its wait/countdown hooks and outbound
`PLAYER_DIED` frame, supply its built JAR:

```sh
./gradlew --no-daemon --max-workers=2 runGametest \
  -Pfabric_version=0.156.0+26.2 \
  -PlinkedHardcoreJar=/absolute/path/to/linked-hardcore/fabric-mod/build/libs/fabric-mod-0.1.0.jar
```

The companion JAR is a test runtime dependency and is never bundled or required
for standalone Shared Vitals. Without it, the actual-companion test case returns
without running its compatibility assertions; the other linked-state tests still
run. The optional transfer mixin targets Linked Hardcore's
`TransferCountdown.waitForServer(MinecraftServer)` and
`TransferCountdown.start(MinecraftServer)`. No protocol opcodes or proxy state
files are modified.

For full deployment validation, install both mods on every backend, enable the
mode through each backend console, and connect two real clients through Velocity.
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
`main` or `codex/development`. CI and release automation target 26.2.
The 26.3 target has local build verification and no CI run.

`.github/workflows/release.yml` runs on pushes to `main` only. Once the build and
release checks pass, it creates a draft, uploads the assets, downloads them to
verify their checksums, and publishes the release. A failed upload or verification
leaves a draft that can be retried by rerunning the same workflow.

Release versions are `0.1.<release workflow run number>`, beginning with `0.1.1`.
Reruns keep the same version. The JAR metadata also includes `+mc26.2`.
The local version defaults to `0.1.0`; CI overrides it with `SHARED_VITALS_VERSION`.
The workflow never commits version bumps or changelogs back to either branch.

Each release includes:

- `shared-vitals-<version>+mc26.2.jar`
- `CHANGELOG.md`, also shown in the release description
- `SHA256SUMS` for the JAR and changelog

The changelog lists non-merge commit subjects since the newest published release
that is an ancestor of the released commit. The first release includes all commits.
Use clear commit subjects and pull request squash titles so the bullets explain
what changed. Merge commits are omitted because their constituent commits are listed.

Publication uses the repository's automatic `GITHUB_TOKEN` with `contents: write`.
No personal access token is needed. The release always targets the triggering
commit, even if `main` moves while the build runs.

The `origin` remote points to `https://github.com/evan6509/shared-vitals.git`.
Development work stays on `codex/development` until you choose to release it.
