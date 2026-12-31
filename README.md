# Shared Vitals

A server-side Fabric mod for Minecraft 26.2, 26.3, 26.4, and 26.4.1. Survival and
adventure players share health, hunger, absorption hearts, status effects, and death
across every dimension.

Headless GameTests cover all four versions, both standalone and with Linked
Hardcore. Multiplayer client playtesting is still needed.

- Mod name: **Shared Vitals**
- GitHub repository: [shared-vitals](https://github.com/evan6509/shared-vitals)
- Mod ID: `shared_vitals`
- Java **25** is required. Use the mod JAR for your exact Minecraft version.

| Minecraft | Minimum Fabric Loader | Fabric API build | JAR suffix |
| --- | --- | --- | --- |
| 26.2 | 0.19.3 | `0.154.2+26.2` | `+mc26.2.jar` |
| 26.3 | 0.19.5 | `0.165.0+26.3` | `+mc26.3.jar` |
| 26.4 | 0.20.1 | `0.169.4+26.4` | `+mc26.4.jar` |
| 26.4.1 | 0.20.1 | `0.170.1+26.4.1` | `+mc26.4.1.jar` |

## Download

On [GitHub Releases](https://github.com/evan6509/shared-vitals/releases), choose
the asset matching the suffix above. If the target hasn't been published yet,
use the [build instructions](#build). Each release includes `CHANGELOG.md` and
`SHA256SUMS`.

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
folder. Standalone sharing needs no commands or configuration; Linked Hardcore
integration is opt-in.

The shared health cap is the smallest maximum health among living participants,
so health-changing effects cannot leave different players with different values.
Food ticks, peaceful regeneration, and status-effect ticks use the first living
participant to join as their vanilla context (including dimension-specific
gamerules and location-dependent effect behavior). Shared effects have one clock.
Infinite effects keep their timing across leader changes and saved-world
reloads. The clock pauses while no participants are online.
Teams and configurable sharing groups are not included.

## Linked Hardcore integration

Install Shared Vitals and a matching Linked Hardcore Fabric JAR on **each
backend**. On versions with modifier selection, choose the next fresh run from
Velocity with the `linkedhardcore.modifier` permission.

```mcfunction
/linkedhardcore modifier sharedvitals
/linkedhardcore modifier status
```

The proxy controls the active run. When it selects `sharedvitals`, sharing and
Linked Hardcore death handling activate together. For `none` or a different
modifier, Shared Vitals leaves players' health, hunger, effects and deaths alone.
Use `/sharedvitals status` on a backend to check the current mode. A saved local
setting cannot override a proxy assignment.

On **older companions without modifier selection**, enable integration on each
backend as an operator (permission level 2) or from its console.

```mcfunction
/sharedvitals linkedhardcore true
```

This legacy setting defaults to **off**. The command takes effect immediately
and saves `config/shared-vitals.json`, outside
the world folders that Linked Hardcore's reset executor deletes. Configure each
backend once, including standby backends, using their consoles if needed. It
does not need to be enabled again for each new world.

Health and hunger still share during play. On the first actual player death
(including an excluded game mode), Shared Vitals leaves that death for Linked
Hardcore to report and puts surviving participants into spectator. It does
not kill teammates or create extra death
reports. Linked Hardcore handles its wait/countdown, death counters, run timer,
proxy transfer, and world reset as usual. A totem save does not end the run.

If someone still owes a standalone death from the End credits when integration
starts, they enter spectator mode in that world. This keeps the old death from
triggering a transfer. The obligation stays with the saved world and applies
if they return to survival or adventure there in standalone mode. If integration
starts before the first standalone respawn, new arrivals also wait in spectator.
After a real respawn opens the next life, they can switch to survival or adventure.

Accepted proxy wait and countdown messages also mark the source world as ended.
This covers a death on another occupied backend or a handoff recovered after
a proxy restart. Respawns, late joins, and ordinary source-server restarts stay in
spectator until the transfer finishes. A fresh destination world starts a new
full pool. This does not copy player inventories or change proxy routing.

With a legacy companion, `/sharedvitals linkedhardcore false` restores ordinary
Shared Vitals death behavior during an active run. Mode changes are refused once
a source run has ended. Startup rejects an enabled local configuration if the
companion was removed. Your existing Linked Hardcore backend/proxy setup is still
required. Use a companion JAR for the same Minecraft version and a Fabric API
version satisfying both mods. On Minecraft 26.2, the companion needs at least
**0.156.0+26.2**, above the standalone build pin. See the
[companion checks](docs/DEVELOPMENT.md#linked-hardcore-checks) for test coverage.

To reuse a backend as standalone after a linked run has ended, stop it, set
`linkedHardcore` to `false` in `config/shared-vitals.json`, and start the backend
without the companion. Run `/sharedvitals recoverstandalone` as an operator to
start a fresh shared pool in the existing world. Switch players who should
rejoin to survival or adventure.

Sharing is local to each backend. This mode supports Linked Hardcore's group
handoff between backends; it does not synchronize individual health/hunger
changes between separate, simultaneously active servers.

## Build

Use JDK 25 and the included Gradle wrapper (Gradle 9.9.4).

```sh
./gradlew --max-workers=2 build
./gradlew --max-workers=2 -Pminecraft_version=26.3 build
./gradlew --max-workers=2 -Pminecraft_version=26.4 build
./gradlew --max-workers=2 -Pminecraft_version=26.4.1 build
```

On Windows, use `gradlew.bat` with the same arguments. Minecraft 26.2 is the
default and writes to `build/libs/`. Other targets write to `out/mc<version>/libs/`,
for example `out/mc26.4.1/libs/shared-vitals-0.1.0+mc26.4.1.jar`.
The `-sources.jar` files are for development. `SHARED_VITALS_VERSION` overrides
the local `0.1.0` version during release builds.

See [local checks](docs/DEVELOPMENT.md#local-checks) for the standalone GameTests
and Python tests. The [Linked Hardcore checks](docs/DEVELOPMENT.md#linked-hardcore-checks)
cover legacy companions and separate runs for selected and inactive modifiers. Only Minecraft
26.2 needs the `-Pfabric_version=0.156.0+26.2` override for those tests.
Velocity handoffs and world resets still need manual validation.

## Contributing and releases

Work on `codex/development`. Merge into `main` when you want a release.
Pushes to `codex/development` and pull requests targeting it or `main` run
Python tests, wrapper builds, standalone and Linked Hardcore GameTests, and
JAR verification for each Minecraft target.

Every push to `main` triggers the release workflow, including direct commits and
merges. After all targets pass, it creates a draft GitHub Release, uploads all four
mod JARs, `CHANGELOG.md`, and `SHA256SUMS`, downloads and verifies the assets,
then publishes.
A failed upload or verification leaves a draft for retry. Versions are
`0.1.<release workflow run number>`. Reruns retain the same version. The workflow
does not commit version bumps or changelogs back to the repository.

See [the development guide](docs/DEVELOPMENT.md) for branch and release details.
