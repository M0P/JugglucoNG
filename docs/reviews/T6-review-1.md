# Review T6 – Runde 1 (Code-Janitor, technische Schuld des Diffs)

**Arbeitspaket:** T6 (Ticket `TICKET-T6.json`), Branch `feature/m0p/t6`, Review-Revision `c3d1ddca93fe1075706e858d992f58cf052761c3` (uncommitter Arbeitsbaum; keine Commits, keine Git-Mutationen).

**Methode:** Read-only. Keine Code-, Test-, Config- oder Gate-Änderungen, keine Git-Operationen. Einzige Aktion außerhalb des Lesens: der in der Aufgabenstellung zugelassene, isolierte Testlauf.

## Outcome

Keine Änderungen nötig; keine gefundene Schuld (keine Critical-, High- oder Medium-Befunde). Die fünf Scope-Dateien und die neue Testdatei erfüllen den T6-Vertrag; der zugelassene Testlauf ist grün.

## Scope und Expansionsen

- Scope (read-only geprüft): `Common/src/main/java/tk/glucodata/alerts/AlertRepository.kt`, `Common/src/main/java/tk/glucodata/alerts/AlertRuntimeManager.kt`, `Common/src/main/java/tk/glucodata/alerts/DeltaAlarmState.kt`, `Common/src/main/java/tk/glucodata/GlucoseDelta.java`, `Common/src/test/java/tk/glucodata/alerts/AlertThresholdDeltaUnitTests.kt` (untracked, 28 Fälle).
- Ausweichungen: untracked `docs/features/T6.md` erschien im Verlauf (nicht von mir erstellt; außerhalb des Scopes, nicht geprüft). Build-Outputs unter `Common/build/` (dispositiv).
- Expansionsen (safe, von der Aufgabenstellung erlaubt): Testlauf des Filters `tk.glucodata.alerts.*`; statische Verifikation per Grep (Legacy-Schlüssel nur lesend; eine einzige `displayToMgDl`-Callstelle) und `git diff --check` (sauber), `python3 scripts/ui-guardrails.py` (Exit 0).

## Prüfergebnis (Befundliste: keine)

Verifiziert gegen den T6-Vertrag, jeweils mit Belegstelle:

- Kanonische Int-Schlüssel `thresholdMgdl` / `deltaThresholdMgdl` / `deltaBorderMgdl` (`AlertRepository.kt:82,111,112`); die Altschlüssel `keyThreshold` / `keyDeltaThreshold` / `keyDeltaBorder` werden nur gelesen (Grep: keine `putFloat`/`remove` für diese Schlüssel).
- `readGlucoseValue` (`AlertRepository.kt:187`): Legacy ≤ 22.5 → mmol/L, ≥ 40 → mg/dL, Zwischenbereich (22.5, 40) → Type-Default ohne Persistenz; kanonischer Wert validiert (≥ 0, ≤ 500) und in Displayeinheit zurückgerechnet; keine Schreibback beim Lesen.
- `readDeltaThreshold` (`AlertRepository.kt:236`): [0.1, 1) → mmol/L; [1, 2.5] → ambiguous → Type-Default; (2.5, 45.0455] → mg/dL; kanonisch außerhalb von [0, 45.0455] → Default.
- `saveToPrefs` (`AlertRepository.kt:777-…`, `:813-…`, `:825-…`): `null` entfernt nur den Canonical-Key; unveränderter Anzeigewert (`effective == config`-Vergleich) schreibt nichts; sonst `putInt(round(display × (isMmol ? 18.0182 : 1)))` — einmaliges Runden beim Schreiben.
- `AlertRuntimeManager.kt:868-870`: `glucoseValue`, `deltaThreshold`, `deltaBorder` werden vor `DeltaAlarmState.shouldTrigger` per `displayToMgDl` (`AlertRuntimeManager.kt:1056`) nach mg/dL konvertiert; `DeltaAlarmState` hält History, `runReferenceValue` und die `value`/`deltaThreshold`/`deltaBorder`-Parameter in mg/dL (`DeltaAlarmState.kt` Doku). `GlucoseDelta.delta(...)` ist unit-agnostisch; nur die Callstelle wandelt um.
- `migrateLegacyThresholdIfUnchanged` (`AlertRepository.kt:1028`): beide Keys gelten als „bereits konfiguriert“ (Presence-Check).
- Kommentaränderungen (`GlucoseDelta.java`, `DeltaAlarmState.kt`) schärfen den Einheitenvertrag, keine Falschdarstellung gefunden.

## Checks

| Check | Befehl | Ergebnis |
|---|---|---|
| Alert-Paket-Filter (Mobile) | `GRADLE_USER_HOME=/home/vibe/.gradle JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$TMPDIR -Duser.home=$XDG_STATE_HOME/home" ./gradlew :Common:testMobileDebugUnitTest --tests 'tk.glucodata.alerts.*'` | 394 Tests, 0 Failures, 0 Errors (XMLs unter `Common/build/test-results/testMobileDebugUnitTest`) |
| Neue Testklasse | gleicher Lauf, Filter `tk.glucodata.alerts.AlertThresholdDeltaUnitTests` | 28 Tests, 0 Failures, 0 Errors |
| `git diff --check` | `git diff --check` | sauber (Exit 0) |
| UI-Guardrails | `python3 scripts/ui-guardrails.py` | Exit 0, alle Checks ok |

Nicht gelaufen (fehlende Evidence): Wear-Flavor-Filter (`:Common:testWearDebugUnitTest --tests 'tk.glucodata.alerts.*'`), Full-Suite/Assembly. Kein Device/ Hardware-Validierung.

## Gaps

- Wear-Flavor-Testlauf nicht ausgeführt (Aufgabenstellung nennt nur den Mobile-Filter); die Wear-Seite ist durch `WearAlertConfigSync`-Tests in der Mobile-Läufe nicht abgedeckt.
- `docs/features/T6.md` (untracked) wurde nicht im Scope geprüft.
- Bestehende, dokumentierte Randnotiz (nicht gefundene Schuld): für native-typbasierte Alerts wird der Canonical-Threshold geschrieben, aber von `loadConfig` (Natives als Quelle) nie gelesen — siehe Code-Kommentar in `saveToPrefs` und `docs/features/T6.md`.

## Dokumentation

Dieser Record: `docs/reviews/T6-review-1.md`.

Verdict: PASS
