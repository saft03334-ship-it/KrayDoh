# Area Miner

A client-side Fabric mod for Minecraft Java 1.21.11. Select a box, run `/areaminer start`, and the
mod walks to the blocks and mines the whole area top-down.

## Selecting the area
- Hold a **wooden axe**: left-click a block = corner 1, right-click a block = corner 2
  (nothing is broken or stripped while selecting).
- Or `/areaminer pos1 [x y z]` and `/areaminer pos2 [x y z]` (no coordinates = the block you're looking at).
- The box is outlined with particles.

## Commands (alias `/am`)
| Command | What it does |
|---|---|
| `/areaminer start` / `stop` | start / cancel mining |
| `/areaminer status` | show the selection and progress |
| `/areaminer clear` | forget the selection |
| `/areaminer walk on\|off` | auto-walk (on by default); off = only mine what's within reach |
| `/areaminer wand on\|off` | enable/disable the wooden-axe selector |

## How it works
- Mines the highest reachable block first (nearest first), with the best hotbar tool.
- When nothing is in reach, an A* pathfinder finds a spot from which the next blocks are reachable.
  It walks, jumps up 1-block steps, drops up to 3 blocks, and tunnels through blocks that are inside the area.
- It avoids lava/water/fire/cactus/magma/cobwebs, stops if you take damage, and pauses while a menu is open.

## Build
Requires JDK 21.

    gradle build          # or ./gradlew build if you generate the wrapper (see below)

The jar is written to `build/libs/areaminer-<version>.jar`. Drop it in `.minecraft/mods` with Fabric Loader and Fabric API.

## GitHub Actions
`.github/workflows/build.yml` builds on every push/PR (it installs Gradle 9.2.1 itself, so no wrapper is needed).
- Download the jar from the run's **Artifacts** section.
- To publish a release: `git tag v1.0.0 && git push --tags` - the jar is attached to a GitHub Release automatically.
- Optional: run `gradle wrapper --gradle-version 9.2.1` once locally and commit the generated files to get `./gradlew`.

## Note on servers
The mod breaks blocks without aiming at them and walks automatically. Anti-cheat may flag this; use it in
singleplayer or on servers that allow automation.
