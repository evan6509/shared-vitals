# Shared Vitals server plugin

One standalone Java 25 plugin for Minecraft 26.2 and 26.3. Survival and adventure players on the same server share one pool across worlds. Creative and spectator players are excluded. **A death can kill every participant and cause ordinary inventory drops.** Try it on a disposable server first.

## Build and install

From the repository root with JDK 25, use the existing Gradle 9.6.1 wrapper. The plugin has its own build and settings.

```sh
./gradlew -p server-plugin --no-daemon --max-workers=1 build
```

On a shared Linux build host, the full clean verification command used here with cached dependencies was

```sh
flock /tmp/evan-mc-ports-build.lock ./gradlew -p server-plugin --no-daemon --max-workers=1 --offline --console=plain clean build --continue
```

Omit `--offline` for a first build. The `jar` task builds just the plugin. The `build` task also runs all platform and loader tests. For a single suite use `test` for Spigot 26.2, or a task such as `testFolia263` or `loadSpigot263`. Reports are under `server-plugin/build/reports/tests/<task>/index.html`.

1. Stop the target Spigot, Paper, Purpur or Folia server.
2. Copy only `server-plugin/build/libs/shared-vitals-server-0.1.0.jar` into its `plugins/` directory. Remove any older copy.
3. Start the server on Java 25. Sharing starts automatically. There are no commands, configuration files, client mods or companion plugins required.

## Behavior

- The first eligible living player seeds the pool. Joins, reconnects and switching back into survival or adventure adopt the current pool. Entrants apply shared effects before reporting their maximum health. The smallest resulting maximum limits the group, including when another plugin rejects Health Boost. The pool remains in memory when everyone disconnects.
- Each owner samples the actual result of local gameplay every tick. A synchronized pool combines differences from the last values written to that player. Hits on separate players add together, including simultaneous consumption of the same golden hearts. Direct health writes avoid another damage event, armor wear or recursive damage. Armor, cooldowns and ordinary damage protection stay local to the victim.
- Food and saturation changes are shared. The first living participant carries the accumulated exhaustion. Others contribute their own activity and start the next sample with zero local exhaustion. Only the first participant drives recurring food regeneration, starvation, peaceful refill, regeneration effects, poison, wither and hunger costs. Food regeneration and its exhaustion cost stop at the shared maximum. The role passes to the next participant on departure.
- Non-instant potion effects share their strength, appearance and remaining duration. The first participant supplies the duration clock. A follower reaching local absorption expiry first keeps the group's remaining hearts until the shared effect ends. Removal on another participant, including milk, propagates at reconciliation. Effects are applied before golden hearts so new recipients adopt the remaining amount. An old absorption effect expiring cannot erase a newer grant. Instant effects contribute through their observed changes.
- A confirmed death or combined lethal damage ends the life. Teammates are set to zero health on their own threads. Joining a dead pool also causes death. The first living tick after respawn starts a fresh pool at full health, 20 food, 5 saturation and zero exhaustion and absorption. Delayed teammate deaths belong to the ended life. A player who disconnects before delivery still owes that death on their next eligible login during the same server session. Later respawns adopt the current values.
- Spigot uses synchronous tasks. The isolated Paper-compatible adapter uses repeating entity schedulers, checks ownership before player access, follows migration and releases retired sessions without reading a retired player. No cross-region player calls or blocking waits are required.

## Verification

The main sources compile against Spigot 26.2 and only the scheduler adapter compiles against Folia 26.2. Each suite uses the packaged JAR and one isolated server API.

| API | Minecraft 26.2 | Minecraft 26.3 |
| --- | --- | --- |
| Spigot | 26.2-R0.1-SNAPSHOT | 26.3-R0.1-SNAPSHOT |
| Paper | 26.2.build.135-stable | 26.3.build.278-stable |
| Purpur | 26.2.build.2633-stable | 26.3.build.2662-stable |
| Folia | 26.2.build.7-beta | 26.3.build.31-stable |

The tested Spigot API snapshot JARs had these SHA-256 digests.

```text
8c7bd2071d8fb85afa1331b3aa240a8507a73b5f661fa7084edcd06a2d9725f8  26.2
41f378819cdcac9cdb773d5573e6cac5f2ad4db93bdd14a4ba9f4575ac0cd4d5  26.3
```

The shared tests use simulated player state and Bukkit events to check damage, healing, food, exhaustion, caps, game modes, death, respawn and periodic event filtering. Effect tests exercise the pool with simulated potion snapshots. Separate Spigot tests load, enable, synchronize and disable the JAR through each API's JavaPluginLoader with a mock server. Both Folia suites compile the corresponding dev bundle's entity scheduler and tick list against small test fixtures. Two executor threads exercise simultaneous changes, ownership changes, migration, retirement, rejected scheduling and delayed death delivery after reconnecting on a different region. Test fixtures and server APIs stay out of the plugin JAR.

## Limits of this port

- No live server or connected clients were tested. Vanilla combat, totems, potion application, inventory drops, hardcore rules, world transitions and interaction with other plugins still need gameplay checks.
- Changes normally converge over one or two player ticks. A paused region can lag longer. Same-player actions between samples are observed as a net change. Ordering near caps, simultaneous grants or removal of absorption, and conflicts with plugins that cancel or rewrite health, death or effects can differ from Fabric. A victim's vanilla totem can act before a confirmed local death. Combined lethal damage and propagated deaths bypass additional totem checks.
- The plugin uses vanilla local absorption capacity. Direct grants beyond a recipient's capacity can be clamped. Potion duration can drift by a few ticks. Hidden effect chains, location-dependent side effects and internal food timers are not synchronized. The periodic event filters depend on the server's Bukkit cause classifications.
- There is no saved pool across restarts, cross-server sharing, shared hurt animation or sound, or Linked Hardcore integration. The Fabric build, saved data and deployment workflows are independent.
