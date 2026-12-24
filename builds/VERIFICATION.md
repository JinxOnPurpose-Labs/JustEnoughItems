# Verification for 32.5.0.18+jinx-client.1

- Minecraft 26.4, Java25, Fabric Loader0.20.1, Fabric API0.169.4+26.4.1, Mezz Config0.7.6.
- Upstream Spotless checks pass without suppressions. Library: **161 tests, zero failures/errors/skips**, including ten new planner cases.
- Fabric production build, access-widener validation, **six required Fabric server game tests**, and all3939 bundled-class bytecode checks pass.
- Two successful disposable standalone vanilla-server runs without JEI, the final repeat using final compiled development-runtime code after style fixes (not a separate launch of the shaded distribution JAR). Each aggregate client case covers normal/max2×2 and3×3 transfers, pure previews, window-close cancellation, server-JEI absence and actual server inventory counts. Final repeat has one aggregate test, zero failures/errors/skips. No production account/world/server used.
- Eleven changed production/nested classes match the built JAR byte-for-byte. Metadata, license presence, absence of test fixtures/private workspace paths, and checksum checked separately.
- No physical user/full-modpack/custom-machine/anti-cheat acceptance claim. Final settling is not a server acknowledgement. Retain backups; use a duplicate instance first.

The source and JAR are retained together in this commit; see SHA256SUMS for exact bytes. Tests use fixture console commands only on their owned temporary localhost server. The production fallback sends ordinary inventory pickup/place actions, not those console commands.
