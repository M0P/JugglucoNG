# T5 Review (docs-only, branch `feature/m0p/t5`, package commit `ab40cde07`)

## 1. Ticket delivery
`docs/features/T5.md` contains all required parts: Problem (Context, :13-22), scenarios A–D (:115-215), requirements for a design (:217-227), open questions (:229-250).

The ticket literally asks for an upstream issue; the package instead posted the German issue text to Trilium. I verified the delivery claim read-only: note `CC9JUJDpuyuQ` exists with the stated title, its parent is `npW6Ku8iQ8L7` ("JugglucoNG"), and its content contains Problem, Szenarien A–D with verification, Anforderungen and Offene Fragen. The deviation is disclosed (`T5.md:30-40`) and grounded in the missing upstream write credential (`docs/features/T4.md:21-43`). Acceptable in this environment, but it is not an upstream issue.

## 2. Independently verified code claims (sample, all accurate)
- `AlertRuntimeManager.kt:58-65` priority list; `:340` `firstOrNull { it in activeTypes }`; `:351-360` HIGH fall branch (`cancelRetrySession(..., "high-falling")` + `markPendingDelivery`); `:362-364` `!shouldTryFire` early return; `:368-371` snooze; `:385-388` rearm cooldown. Grep over `Common/src/main` confirms `markPendingDelivery` call sites only at `:73`, `:358`, `:369`, `:388`.
- `AlertEpisodeState.kt:15-26` `entered` recomputed per pass; `:28-32` `markPendingDelivery` only for active keys; `:56-58` `shouldTryFire = entered || pendingDelivery`.
- `Notify.java:2038-2042` `isSameRetryFamily`; `:2076-2084` exact-kind cancel (`:2080-2082`); `:2236-2241` `syncRetrySession` only from the committed delivery (sole call site `:2240`); `:2254-2258` retry-disabled cancel; `:2284-2289` `kindChanged` → `updateFrom` → `retriesUsed = 0`; `:4298-4303` family ids, consistent with `AlertType` ids (`AlertConfig.kt:9-19`: LOW=0/VERY_LOW=5/PRE_LOW=7, HIGH=1/VERY_HIGH=6/PRE_HIGH=8/PERSISTENT_HIGH=10).
- `StandardGlucoseAlertEvaluator.kt:91-113` margin only while `wasActive`; `:173` PRE_HIGH entry condition; `AlertGlucoseMath.kt:17-20` projection; `FallSuppressionPolicy.kt:31` with sole production call site `AlertRuntimeManager.kt:352`; `AlertConfig.kt:330,338` margins 20/10 mg/dL.

## 3. Cross-references
- `T1.md:43-52` "Known residual effect" exists and matches `T5.md:192-196`.
- B1 §2 exists (`B1.md:59` "Delivery owner selected by eligibility").
- `T4.md:21` "Delivery status" exists.

## 4. Honest framing (naive fix vs. live defect)
A, B and C each carry an explicit scope note that they are failure images of the naive PR-head selector, not live upstream defects (`T5.md:141-150`, `:167-171`, `:192-196`). D has no such note, but is covered by the preamble (`:117-119`); under current selection HIGH (index 3) always precedes PRE_LOW/PRE_HIGH, so D cannot occur upstream either. No overclaim found.

## 5. Minor findings (non-blocking)
1. `T5.md:271` says "only `docs/features/T5.md` is new (untracked)" — stale for the committed state `ab40cde07`; the worktree is otherwise clean (`TICKET-T5.json` excluded via `.git/info/exclude:25`).
2. `T5.md:81-83` cites `:2272-2292` for the kind takeover; the same-family takeover is `Notify.java:2284-2289`, while `:2272-2283` is the cross-family replacement.
3. `T5.md:88` "`highFallingSuppresses` has no other call site" holds for production code only; tests call it (`FallSuppressionPolicyTests.kt:62-82`).

## 6. Limitations
The history table (`c297de454`/`dbef5d6a7`/`ee320ae49`/`45e2204b6`) and the quoted `StandardAlertSelection.kt` could not be re-executed here (no shell/git in this review runtime). They are consistent with `T1.md:25-35`, `T4.md:333`, `B1-review-1.md:11` and the absence of `StandardAlertSelection` from the tree. The reflog confirms the package branch started at `7b697174c` and contains only `ab40cde07`.

Verdict: PASS
