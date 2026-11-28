Objective: the side navigation rail stays visible (and usable) in the screens that are separate Activities — series detail, search and settings — instead of disappearing.
Branch: main (uncommitted; commits only when the user asks). Delivery: ask-on-risk. Test runner: `./gradlew :app:testDebugUnitTest` (JVM) + emulator for focus/UI.

## Specs

- S1 — From the audit item 8, accepted by the user: "**Al entrar a la ficha, la búsqueda o los ajustes, la barra lateral desaparece.** Se siente como cambiar de app. Netflix y Prime la mantienen, o al menos el mismo encabezado." User request: "continua con el putno 8".
- S2 — Constraint (project rule, docs/navigation.md): opening the series detail is ALWAYS `startActivity(SeriesActivity)`, never `replace` in `fragment_container`. The detail, search and settings stay separate Activities; the rail goes to them.
- S3 — MainActivity's rail must behave exactly as today (open on focus after the first key, labels, scrim, profile avatar, end items pointing to themselves, BACK levels).
- S4 — Assumption: in a secondary screen, choosing a section (Inicio/Catálogo/Horario/Mi Lista) returns to MainActivity on that section; Buscar/Ajustes open their screen (or are the current one, marked as selected). BACK keeps its current meaning in those screens.

## Tasks

- T1 [S2,S3] Extract the rail layout + behaviour into a reusable `NavRail` (layout `view_nav_rail`), MainActivity uses it with no behaviour change. Route: inline. Status: done.
- T2 [S1,S4] SeriesActivity shows the rail; sections jump back to MainActivity. Route: inline. Status: done.
- T3 [S1,S4] SearchActivity and ProfileSettingsActivity show the rail. Route: inline. Status: done.
- T4 [S1-S4] Docs (navigation.md) + emulator verification of focus paths. Route: inline. Status: done.

## Log

- L1 (2026-11-28) User: "continua con el putno 8".
- L2 Route: all inline — one behaviour, no parallel units, no writer trigger. Risk: item 6 (D-pad focus has no tests; verified on the emulator).
- L3 T1 done: `view_nav_rail.xml` + `ui/NavRail.kt`; MainActivity delegates. Emulator: LEFT from banner opens rail with labels/profile, DOWN to Catálogo, RIGHT enters, BACK chip→rail→exit dialog→rail (same as before). A first emulator run used a STALE APK (build had failed on a removed import) — re-run after a green build.
- L4 T2/T3 done. Found on the emulator: with the rail OPEN, DOWN from Buscar jumped to the search results (geometry + the gap before Inicio) — fixed for every screen by chaining UP/DOWN in NavRail. LEFT from content landed on whatever rail item was level with it (Ajustes from the episodes) — fixed with `entryItem` (ficha→Inicio, búsqueda→Buscar, ajustes→Ajustes; MainActivity unchanged).
- L5 Verified: Main rail DOWN/UP full chain both ways and ends; Main LEFT from a card → nav_home; ficha LEFT from Reproducir and from an episode → nav_home; búsqueda LEFT from results → nav_search; Catálogo from the ficha rail → MainActivity reused (no profile picker) on Catálogo; Inicio from Ajustes → MainActivity, banner focused; avatar in Ajustes → focus back to Perfiles (no new screen). JVM tests + lint + assemble green.
- L6 Committed d7b2a42 (NavRail refactor), 2d15bce (rail in 3 screens); Gentle AI review (reliability+readability) approved + acknowledged. Advisories fixed in e34066a: rail no longer auto-opens while the ficha loads (keyTicks guard), nav_scrim moved into the shared <merge> layout, section range from tabTags. Released v1.5.26 (versionCode 36).
