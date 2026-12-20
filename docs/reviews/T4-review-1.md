# Review T4 – Runde 1

**Prüfbasis:** Branch `feature/m0p/t4`, Startcommit `f0e98a9d0`, Change Set =
neu: `docs/features/T4.md` (349 Zeilen, uncommitted). Unabhängiges READ-ONLY
Review durch den `code-reviewer`-Subagenten; Bericht unverändert gespeichert
(keine Koordinator-Kürzungen).

## Review report — T4 (PR #1214 description & thread replies)

**Summary.** The single deliverable `docs/features/T4.md` (349 lines, uncommitted) fully satisfies the ticket. All seven PR-description content bullets are present in §1, they match the actual code as I verified it, no forbidden content (non-executed runs, device/hardware claims, adoption of T5/T6/T7) appears, the thread mapping is internally consistent with the ticket wording, and the 403 blocker is documented without claiming anything was posted. No Critical, High, or Medium findings. Two non-blocking Minor suggestions.

**Finding counts:** Critical 0 · High 0 · Medium 0 · Minor 2 (suggestions).

### Acceptance criteria (all VERIFIED)

| Criterion | Status | Location / evidence |
|---|---|---|
| Problem + cause (unit error of margin) | PASS | `T4.md:55-62` — bare float in display unit, unit-dependent default, no conversion, 10 mg/dL → 10 mmol/L ≈180 mg/dL. |
| Solution per T2 (all 8 sub-points) | PASS | `T4.md:66-95`: base mg/dL, new key, legacy read-only, round-once-on-write, no write-back on read, unchanged-display rule, type default for ambiguous legacy, canonical bound. Verified in `AlertRepository.kt:32-33, 90-92, 102-140, 601-660` (read path has no write; `putInt` + `Math.round(...)` at :656-659; unchanged guard at :651-655; `MAX_REARM_MARGIN_CANONICAL_MGDL = maxOf(50, 3×18.0182)=54.0546`). |
| Explicit deviation + 3 rationales + "your call" | PASS | `T4.md:99-122`: explicit "You asked to store full precision… This PR stores whole mg/dL instead"; sensor 1 mg/dL (:106); no drift (:103-104, :108-111); 0.1 mmol/L round-trip "asserted by the tests" (:112-114); overrule offer "If you prefer exact `Float` … say so" (:121-122). Matches `TICKET-T4.json` "Entscheidung des Nutzers". |
| Tests 1–16, JVM only, no unexecuted-run claims | PASS | `T4.md:124-158` lists all 16 cases; heading "JVM only; no device or hardware test". 33 `@Test` confirmed in `RearmMarginUnitTests.kt`; case map confirmed in `T3.md:24-43`; executed numbers (33/6/7 = 46/flavor, 0 failures/errors) confirmed in `T3.md:97-99`. |
| Known limits (3) | PASS | `T4.md:162-169` — ambiguous legacy → type default until next entry; hysteresis blocking of lower alarms; legacy key never written / rollback sees old state. Code `AlertRepository.kt:130-135` and `:649-660` support both storage limits. |
| Explicit exclusions T5/T6/T7 | PASS | `T4.md:171-176` — delivery-owner change, PERSISTENT_HIGH + delta fields (issue #1215), end-to-end mg/dL switch. No excluded behavior is adopted in the text. |
| Review threads: answer Migration + Delivery-Owner; leave retry-takeover + maintainer-approval open | PASS | `T4.md:187-258`: answered 4989570200 (Migration) and 4989570196 / 4989588672 / 4992488607 (Delivery owner); untouched 4989588669, 4989588676 (resolved retry) and 4992580597 / 4992571146 (open). Mapping is consistent with the ticket and with T1/T2 (`T1.md:1-46` confirms removed `StandardAlertSelection`, upstream `firstOrNull` selection, documented hysteresis limit). |
| 403/blocker honest, no posting claim | PASS | `T4.md:21-43, 320-347` — each attempted endpoint and 403 listed; "Nothing in this document claims the texts were posted" (:43); ready-to-post curl calls use `$GH_TOKEN` placeholder, no real credential. |
| Project rules (smallest change, safety, no secrets) | PASS | Only the doc added (coordinator evidence); no code/test/gate changes; no credentials or health data in the file. |

### Required fixes
None.

### Optional suggestions (non-blocking, Minor)
1. `T4.md:117-119` — the fifth rationale bullet states full-precision floats "would let phone and watch store different values for the same margin (10.81 vs 11)". Verified `WearAlertConfigSync.convertDisplayUnit` does round `round(v * MGDL_PER_MMOL)` in the mg/dL direction (:275), but it returns values verbatim when both sides share a unit (:272). The divergence is therefore conditional on a unit-crossing sync; softening "would" to e.g. "can, when units differ" would make the rationale precise. Not a required ticket item.
2. `T4.md:66-70` — "Newly persisted glucose values of the alert configuration are stored in mg/dL" is broad; it is immediately qualified (:68-70) and the delta fields are correctly excluded at :174-175, so this is not a contradiction, but scoping the first sentence specifically to the rearm margin would remove a potential reader ambiguity on a units-safety topic.

### Reviewed change set and limits
- Reviewed: branch `feature/m0p/t4`, starting commit `f0e98a9d0`, working tree with exactly one new untracked file `docs/features/T4.md`. I read the full deliverable, the ticket, AGENTS.md, and the relevant source/test/doc files myself.
- Verified myself (read/grep): `AlertRepository.kt` storage/read/guard/bound logic; `WearAlertConfigSync.kt:270-279`; `AlertRuntimeManager.kt:340`; absence of `alert_rearm_margin_unit_v1` / `ensureRearmMarginUnitMigration` under `Common/src/main`; absence of `StandardAlertSelection` in `Common/src`; 33 `@Test` methods; `T3.md` case map and executed numbers; `T1.md`; `AlertConfig.kt` unit defaults (10/0.6, 20/1.1).
- Accepted from coordinator (I could not re-run): `git status --porcelain` / `git diff --check` clean and only `T4.md` untracked; empty `git diff fcff00b8e...HEAD` for `AlertRuntimeManager.kt`; PR #1214 open/draft state, marker position, 8 threads and the two open IDs. My `shell` and `webfetch` calls were denied by permission, so I could not independently execute Git commands or the GitHub API read — including independent confirmation of every thread's topic label and the 403/token claims. These are consistency-checked, not independently observed.
- No build/Gradle run was executed for this docs-only package, per the project docs rule; the quoted test numbers are T3's recorded results, not a run performed in this package.

Verdict: PASS

## Koordinator-Nachtrag (nach PASS)

Beide Minor-Vorschläge wurden nach der Prüfung übernommen (Zeilenzahl von
`docs/features/T4.md` unverändert, damit alle Zeilen-Referenzen gültig
bleiben):

1. Sichtung 1 (Sync-Rundlauf): Formulierung auf einen einheiten­kreuzenden
   Sync begrenzt (`T4.md:117-119`).
2. Sichtung 2 (Basiseinheit): erster Satz auf den rearm margin begrenzt
   (`T4.md:66-70`), damit der Satz nicht mehr behauptet als der PR liefert.

Verdict: PASS
