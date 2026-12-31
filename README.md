# Shared Vitals

A server-side Fabric mod for Minecraft 26.2 and 26.3 where survival and adventure players
share health, hunger, absorption hearts, status effects, and death across every dimension.

**Status:** active development on `codex/development`. Multiplayer client playtesting
is still needed; the behavior below describes this branch, including changes since v0.1.3.

- Mod name: **Shared Vitals**
- GitHub repository: [shared-vitals](https://github.com/evan6509/shared-vitals)
- Mod ID: `shared_vitals`
- Java **25** is required for both targets. Use the mod JAR for your exact Minecraft version.
- Standalone **26.2** uses Fabric Loader **0.19.3+** and Fabric API **0.154.2+26.2** as its build pin.
- Standalone **26.3** uses Fabric Loader **0.19.5+** and Fabric API **0.165.0+26.3** as its build pin.
  Both targets have headless gameplay tests. Multiplayer client validation is pending.

## Download

Open [GitHub Releases](https://github.com/evan6509/shared-vitals/releases) and
choose the `+mc26.2.jar` or `+mc26.3.jar` asset that matches your exact Minecraft
version. For Spigot, Paper, Purpur or Folia, see the [standalone plugin guide](server-plugin/README.md)
and use `shared-vitals-server.jar`. Each release includes `CHANGELOG.md` and `SHA256SUMS`.

## Gameplay

- Damage and healing immediately update everyone's health. Hits on different
  players add together, including hits in the same tick.
- A hit that lowers shared health or absorption also gives teammates the vanilla
  hurt flash, hurt sound, and camera flinch, including across dimensions. This feedback does
  not apply another hit, damage teammates' equipment, or give them damage immunity.
  Physical knockback stays with the player who was hit. Healing, joins, and
  maximum-health adjustments do not trigger shared hurt feedback.
- Eating feeds everyone. Food level, saturation, and exhaustion are shared;
  everyone's activity contributes exhaustion. Food regeneration and starvation
  run once per server tick, regardless of player count.
- Absorption (golden hearts) is one shared supply. Golden apples and other
  absorption grants give everyone the same amount; damage to anyone consumes
  that supply once before reducing shared health. The absorption effect's
  strength, remaining duration, expiration, and removal are shared too. Late
  joins and reconnects adopt the remaining hearts without refilling them.
  Removing a timed absorption effect preserves hearts still supported by the
  source player's remaining vanilla absorption capacity, including direct grants.
- Status effects are shared, including their strength, remaining duration,
  particles, and normal HUD/inventory icons. Each effect ticks once for the group:
  regeneration, poison, wither, and hunger do not multiply with player count.
  Passive benefits such as speed and fire resistance apply normally to everyone.
  Milk or an effect-removal command on one participant removes the shared effects.
- Armor belongs to individual players. The damage remaining after the victim's
  defenses reaches the shared pools.
  A totem held by the victim can save the group before death is confirmed.
- When one player actually dies, all participating online players die. Other
  players' totems cannot stop that shared death. Ordinary death drops and
  `keepInventory` behavior still apply. Players watching the End credits receive
  their death on return, even if another player has already respawned.
- The first player to respawn starts the next life with full health, 20 food,
  5 saturation, and no absorption. Later respawns join the current pool without
  refilling it. Normal Minecraft respawn rules apply, including hardcore restrictions.
- Late joins and reconnects adopt the current pool. Joining while the pool is
  dead causes death; respawning starts the next life. The pool persists when
  everyone disconnects and through normal world saves/restarts.
- Creative and spectator players are excluded. Switching back to survival or
  adventure joins the current pool immediately.

Install the mod JAR and Fabric API on the server; connecting players can use
vanilla clients. For singleplayer, install them in your Fabric client's `mods`
folder. Standalone sharing needs no commands or configuration.

The shared health cap is the smallest maximum health among living participants,
so health-changing effects cannot leave different players with different values.
Food ticks, peaceful regeneration, and status-effect ticks use the first living
participant to join as their vanilla context (including dimension-specific
gamerules and location-dependent effect behavior). Shared effects have one clock.
Infinite effects keep their timing across leader changes and saved-world
reloads. The clock pauses while no participants are online.
Teams and configurable sharing groups are not included.

## Linked Hardcore integration

Install matching builds of Linked Hardcore and the same modifier JARs on every
Fabric backend, including standbys. Shared Vitals, Manhunt and Death Swap can
stay installed together. Use selector-aware builds of all four mods and the
matching Linked Hardcore proxy. An older core without `isModifierActive(String)`
cannot start Shared Vitals alongside another linked modifier.

With multiple modifiers installed, the default is **none**. An operator can
choose one modifier through Linked Hardcore and check the current and pending
choices.

```mcfunction
/linkedhardcore modifier sharedvitals
/linkedhardcore modifier status
```

Other choices are `manhunt`, `deathswap` and `none`. A change during play takes
effect on the next fresh run. Linked Hardcore carries the choice across backend
rotation. While another choice is active, Shared Vitals leaves players and world
data alone and hides its commands. When selected, `/sharedvitals status` shows
the pool status. With multiple modifiers, the core controls integration and the
legacy Shared Vitals config is left untouched.

Health and hunger still share during play. On the first actual player death
(including an excluded game mode), Shared Vitals asks Linked Hardcore to record
the death for retry before saving the ended world. Linked Hardcore sends the
report. Shared Vitals puts surviving participants into spectator without killing
teammates or creating extra death reports. Linked Hardcore handles its wait/countdown, death counters, run timer,
proxy transfer, and world reset as usual. A totem save does not end the run.

If someone still owes a standalone death from the End credits when integration
starts, they enter spectator mode in that world. This keeps the old death from
triggering a transfer. The obligation stays with the saved world and applies
if they return to survival or adventure there in standalone mode. If integration
starts before the first standalone respawn, new arrivals also wait in spectator.
After a real respawn opens the next life, they can switch to survival or adventure.

Proxy wait/countdown messages also mark the source world as ended, including
when a death occurred on another occupied backend or a proxy restart recovered
the handoff. Respawns, late joins, and ordinary source-server restarts stay in
spectator until the transfer finishes. A fresh destination world starts a new
full pool. This does not copy player inventories or change proxy routing.

### Single modifier and standalone compatibility

With Shared Vitals as the only modifier, the core selects it by default.
Integration defaults to on when Linked Hardcore is present. Explicit overrides
in `config/shared-vitals.json` survive world resets. Use
`/sharedvitals linkedhardcore true` to restore linked death handling after an
explicit opt-out. The legacy `false` setting enables standalone teammate deaths
and is unsuitable for linked runs. Ended worlds reject mode changes. Enabled
integration requires a companion with the durable `preparePlayerDeath(UUID)` API.

For Minecraft 26.2, install Fabric API **0.156.0+26.2** or later for 26.2.
For Minecraft 26.3 use **0.165.0+26.3** and the corresponding companion build.

To reuse a backend as standalone after a linked run has ended, stop it, set
`linkedHardcore` to `false` in `config/shared-vitals.json`, and start the backend
without the companion. Run `/sharedvitals recoverstandalone` as an operator to
start a fresh shared pool in the existing world. Switch players who should
rejoin to survival or adventure.

Sharing is local to each backend. This mode supports Linked Hardcore's group
handoff between backends; it does not synchronize individual health/hunger
changes between separate, simultaneously active servers.

## Build

Use JDK 25 and the included Gradle wrapper (Gradle 9.6.1).

```sh
./gradlew --max-workers=2 build
./gradlew --max-workers=2 -Pminecraft_version=26.3 build
```

On Windows, use `gradlew.bat` with the same arguments. The installable JARs are
`build/libs/shared-vitals-0.1.0+mc26.2.jar` and
`out/mc26.3/libs/shared-vitals-0.1.0+mc26.3.jar`. The `-sources.jar` files are for
development. `SHARED_VITALS_VERSION` overrides the local `0.1.0` version during
release builds.

The repository includes headless GameTests and Python release-tool tests. See
[the local checks and optional companion run](docs/DEVELOPMENT.md#local-checks)
for commands, including the `-Pfabric_version=0.156.0+26.2` override when loading
the real Linked Hardcore JAR. Only runs with that JAR register the five companion
tests. Connected clients, Velocity handoffs and world resets still need manual
validation.

## Contributing and releases

Work on `codex/development`. Merge into `main` when you want a release.
Pushes to `codex/development` and pull requests targeting it or `main` run
Python release-tool tests, wrapper builds, standalone and Linked Hardcore GameTests, and JAR
verification for both 26.2 and 26.3, plus the server plugin build and test matrix.

Every push to `main` triggers the release workflow, including direct commits and
merges. After both Fabric targets and the plugin pass, it creates a draft GitHub Release, uploads both
mod JARs, `shared-vitals-server.jar`, `CHANGELOG.md`, and `SHA256SUMS`, downloads and verifies the assets,
then publishes.
A failed upload or verification leaves a draft for retry. Versions are
`0.1.<release workflow run number>`. Reruns retain the same version. The workflow
does not commit version bumps or changelogs back to the repository.

See [the development guide](docs/DEVELOPMENT.md) for branch and release details.
