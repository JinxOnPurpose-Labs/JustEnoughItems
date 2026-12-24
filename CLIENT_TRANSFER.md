# Personal client-only crafting transfer

An experimental Fabric **Minecraft 26.4 / Java 25** build of JEI, version **32.5.0.18+jinx-client.2**. Original JEI is by mezz, under its existing MIT license. This is not an official release or an upstream submission.

## Install

Download the JAR from [builds](builds/). Replace the old JEI JAR, keeping **one JEI JAR only**. Retain Fabric API and JEI's Mezz Config dependency. Tested with Fabric Loader 0.20.1, Fabric API 0.169.4+26.4.1 and Mezz Config 0.7.6, on Minecraft **26.4**, not a claim of 26.4.1 game compatibility. Try a duplicate launcher instance first and preserve your worlds/configuration.

## Behavior

- Normal ingredient placement and Shift/max-fill for the standard player 2×2 and crafting-table 3×3 grids, even without server-side JEI.
- Uses Minecraft's regular pickup/place inventory actions. The server remains authoritative. Existing server-JEI transfer paths and unrelated feature/permission checks stay unchanged.
- Previews simulate copies without changing inventory. The action queue requires an empty cursor, validates the vanilla layout and inventory state, executes the bounded click batch in one client tick with per-action checks, and stops if the underlying window/inventory changes or the operation times out.
- Old grid contents need room in inventory before placement. Transfers exceeding the 256-action bound are rejected before starting.
- Does not take/craft results automatically, spawn/drop items, use creative actions or send JEI transfer packets in this fallback. Custom machine/furnace handlers are not added. Recipes missing/different on the server cannot be made valid by the client.
- Interrupted transfers can leave legitimate items on your cursor. Inspect them before retrying. There is no artificial per-click pacing or one-second settling wait. Completion means local dispatch finished, **not** server acknowledgement. Later server corrections remain authoritative. Taking a result after dispatch does not leave an old settling guard running. Genuine interruptions show a concise reason without inventory contents.

Use only where inventory automation is permitted. Server restrictions and rejected clicks are not worked around. No game account, launcher profile or remote server is changed by this repository.

## Verification

The library suite includes ten new planner cases for conservation/components/repeated ingredients/alternatives/full inventory/bounds. A targeted actual client test connects to a disposable standalone vanilla server without JEI and exercises single-tick normal/max player-grid and table transfers, a nine-way maximum-fill stress case, immediate manual crafting afterward, pure previews, before-first-action window/snapshot cancellation, absent server JEI and server-reported inventory/cursor state. This is not full-modpack, arbitrary-machine, anti-cheat or physical-user acceptance.

Build with Java 25: `./gradlew --no-daemon --max-workers=1 spotlessCheck :Library:test :Fabric:build`.
Targeted interoperability: `./gradlew --no-daemon --max-workers=1 -PclientTransferOnlyTest :Fabric:runClientGameTestWithoutAmecs` (a display/rendering backend is required). The other original test suites remain selectable without that property. Low-memory runners can set `jei.test.externalServerHeap` for the disposable server; normal default remains 1G.

Published personal binaries are retained with SHA-256 checksums in `builds/`. No Modrinth/CurseForge publication; fork GitHub Actions remain disabled.
