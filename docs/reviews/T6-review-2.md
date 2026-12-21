# Review T6 – Runde 2 (unabhängiges Review)

**Arbeitspaket:** T6 (Ticket `TICKET-T6.json`, Issue #1215), Branch `feature/m0p/t6`, Startcommit `c3d1ddca9`. Vorgehen: read-only, keine Edits, keine Git-Mutationen.

## Scope und Methode

- Geprüft: der komplette Changeset der Aufgabenstellung – `AlertRepository.kt`, `AlertRuntimeManager.kt`, `DeltaAlarmState.kt`, `GlucoseDelta.java` – sowie die untracked Dateien `AlertThresholdDeltaUnitTests.kt`, `docs/features/T6.md` und `docs/reviews/T6-review-1.md`.
- In dieser Session steht kein Shell-Tool zur Verfügung (kein bash/git). `git diff c3d1ddca9`, `git status`, `git diff --check` und Gradle konnte ich deshalb nicht selbst ausführen. Stattdessen habe ich alle vier geänderten Dateien gegen die mitgelieferte Startkopie `<worktree>-baseline` gelesen und verglichen (voller Zeileninhalt, zusätzlich Deklarations-Offsets als Strukturbeweis), ergänzt durch gezielte Greps über `Common/src`.
- Die Pflicht-Review-Kriterien 1–6 des Tickets wurden einzeln gegen Code und Tests abgehakt; die Check-Evidence des Koordinators habe ich an den JUnit-XMLs stichprobenartig nachgerechnet, nicht wiederholt.

## Befundliste

**Keine Verletzung des T6-Vertrags.** Die Produktionslogik (Kanonische Int-Schlüssel, Leseklassifikation, Unchanged-Guard, Umrechnung an der Callstelle) ist korrekt umgesetzt. Gefunden wurden nur Doku- und Teststärke-Punkte, alle niedrig:

1. **Niedrig – Doku-Beispiel numerisch falsch.** `docs/features/T6.md:38-39`: „a stored 121 mg/dL shown as 6.7 mmol/L is not rewritten to 120". `round(6.7 × 18.0182) = 121`, d. h. 121 ist gar nicht instabil; das tatsächlich instabile Beispiel ist 120 mg/dL → 6.7 mmol/L → 121 (so auch im Code-Kommentar `AlertRepository.kt:840-844` und im Test `AlertThresholdDeltaUnitTests.kt:530-544`). Auswirkung: Nur Dokumentation, das falsche Beispiel begründet den Guard nicht korrekt.

2. **Niedrig – Doku-Aussage zur Schlüssel-Hoheit zu eng.** `docs/features/T6.md:36` („only `AlertRepository.kt` touches these key names") und `:102-108` („only `loadFromPrefs()` … No other file touches these key names"). Tatsächlich referenziert auch die neue Testdatei die Schlüssel (`AlertThresholdDeltaUnitTests.kt:202-207`, rein lesend/seedend), und innerhalb von `AlertRepository` liest auch `saveToPrefs` (`AlertRepository.kt:757-769`) `keyThreshold`/`keyDeltaBorder` für den Unchanged-Guard. Auswirkung: Doku-Präzision; die substanzielle Aussage (kein Produktions-Schreibpfad außer `AlertRepository`) stimmt.

3. **Niedrig – Doku-Begründung zum unplausiblen Band ungenau.** `docs/features/T6.md:137-139` begründet das unerreichbare `(22.5, 40)`-Band damit, „their sliders start at 70/126 mg/dL". Der generische Threshold-Slider ist aber 36–360 mg/dL / 2.0–20.0 mmol (`AlertSettingsScreen.kt:2143`); 36–39.9 mg/dL sind dort erreichbar, wenn ein Typ den Slider zeigt (bei den Prefs-Typen nur über einen bereits vorhandenen Altschlüssel, da ihre Default-Schwelle `null` ist). Auswirkung: Begründung stimmt nicht exakt; das Fallback-Verhalten selbst ist ticketkonform.

4. **Niedrig – die 500-mg/dL-Schranke ist teilweise mit einer fremden Ablage begründet.** `AlertRepository.kt:37-42` und `docs/features/T6.md:53-57` nennen den „custom HIGH up to 500 mg/dL"-Slider (`AlertSettingsScreen.kt:878`). Custom-Alerts liegen aber in `tk.glucodata.custom_alerts` (`CustomAlertRepository.kt:9`), nicht im `AlertRepository`. Auswirkung: Nur Begründungstext; die Schranke 500 ist trotzdem sicher (Maximum der Standard-Typen 360 mg/dL / 20.0 mmol, Delta-Border 306 mg/dL).

5. **Info – Legacy-Lesepfad ohne obere Plausibilitätsschranke.** `AlertRepository.kt:203-222`: Jeder Altwert ≥ 40 wird unbegrenzt als mg/dL akzeptiert, während der kanonische Pfad (`:193-200`) bei > 500 ablehnt und `readRearmMargin` (`:136-172`) eine Obergrenze hat. Ein korrupter Altwert (z. B. 1000) würde für `PERSISTENT_HIGH` angenommen und den Alarm dauerhaft sinn halten. Kein Ticketverstoß („≥ 40 = mg/dL"), Auswirkung nur bei korrupten/manuell veränderten Daten.

6. **Niedrig – Teststärke an zwei Stellen schwächer als der Name suggeriert.** `AlertThresholdDeltaUnitTests.kt:321-344` und `:346-369` (unveränderte Glukose über Einheitenwechsel) würden auch gegen den Pre-T6-Code bestehen: Der Einheitssprung erzeugt höchstens einen steilen Delta, danach bricht der Lauf. Die wirklich diskriminierenden Fälle sind die Mid-Run-Varianten (`:371-416`), die gegen den alten Code feuern würden. Ebenso nutzt der Sync-Test (`:1119-1205`) roundtrip-stabile Werte (180↔10.0, 11↔0.6), sodass seine Kanonisch-unverändert-Assertions auch ohne den Unchanged-Guard bestünden; der Guard selbst ist durch `:529-548`, `:629-656`, `:989-1016` abgedeckt. Auswirkung: Kein falsch-grüner Test auf einen echten Defekt – die Anforderung ist durch die Mid-Run-Fälle gedeckt –, aber die Abdeckung ist schwächer als die Doku nahelegt.

7. **Info/Restrisiko – Save-seitige Rundung setzt einen Draft in aktueller Einheit voraus.** `AlertSettingsScreen.kt:83, 91-95` lädt `configs` in `remember` ohne Einheit als Key. Würde `Applic.unit` wechseln, während der Screen in Composition bleibt und danach gespeichert wird, könnte `saveToPrefs` (`AlertRepository.kt:776-787, 813-835`) einen Wert in der falschen Einheit als kanonischen Int schreiben. Dieses Muster ist älter als T6 (gilt identisch für den T2-Rearm-Margin, `:845-856`), und ein Einheitenwechsel führt normalerweise zum Neuaufbau des Screens; deshalb kein T6-Blocker.

Die Qualitäts-Record-Datei `docs/reviews/T6-review-1.md` ist inhaltlich konsistent mit dem Code (alle Zeilenverweise `:82,111,112`, `:187`, `:236`, `:777`, `:813`, `:825`, `:1028`, `:868-870`, `:1056` treffen zu; die 394 Tests der Mobile-Alerts-Filterung ergeben sich exakt als 419 − 6 − 7 − 12 aus den XMLs).

## Check-Evidence (eigene Verifikation)

- **Nur `AlertRepository` berührt die Schlüssel:** Grep über `Common/src/main` nach `_threshold|_deltaBorder|_deltaThreshold` → ausschließlich `AlertRepository.kt:22,80,82,107,109,111,112,1026`. Kein `putFloat`/`remove` auf den Altschlüsseln; `Notify.java` liest nur Sound/Haptic/Delivery-Keys.
- **Struktur der Änderungen gegen die Baseline:** `DeltaAlarmState.kt` und `GlucoseDelta.java` sind rein dokumentarisch (voller Vergleich). `AlertRuntimeManager.kt`: Deklarations-Offsets 823→824, 910→924, 1028→1042, Dateiende 1036→1058 belegen ausschließlich +1 Konstante (`:24`), +13 Zeilen in `evaluateDeltaAlarmLocked` (9 Kommentar, 3 Umrechnungen, 1 Leerzeile) und +8 Zeilen für `displayToMgDl` – keine weitere Logikänderung. `WearAlertConfigSync.kt:260-379` ist zeilengleich zur Baseline.
- **Einzige Umrechnungsstelle:** `AlertRuntimeManager.kt:868-870` (drei Aufrufe), `displayToMgDl` `:1055-1057`; `DeltaAlarmState` hat nur diesen einen Produktions-Callsite (`:878`).
- **Einheitenkonvention:** Nur `unit == 1` bedeutet mmol (`Notify.java:144-152`; `Settings.java:1177` setzt 1, `:1185` setzt 2 für mg/dL) – `displayToMgDl` und `AlertRepository` behandeln 0/2 damit korrekt als mg/dL.
- **Snapshot-Einheit:** `CurrentDisplaySource.kt:241` liest `Applic.unit == 1` bei jedem Resolve; die Signatur von `resolveIncomingReading` (`:226-236`) stimmt exakt mit dem Robolectric-Shadow des Tests überein.
- **Grenzen:** 22.5 → mmol, exakt 40 → mg/dL, dazwischen Default (`AlertRepository.kt:212-222`); Delta 0.1 → mmol, [1, 2.5] → Default, > 2.5 → mg/dL, > 45.0455 → Default (`:254-276`). UI-Grenzen dazu: `AlertSettingsScreen.kt:1385, 1403-1405, 2134-2143`; Defaults: `AlertConfig.kt:300-364`.
- **Testzahlen:** 28 `@Test` in der neuen Datei; XML `testMobileDebugUnitTest` und `testWearDebugUnitTest` je `tests="28" failures="0" errors="0"`; die 28 Testnamen im XML stimmen 1:1 mit den Quellfunktionen überein. Mobile-Summe über alle 37 XMLs = 419 (Zahl für Zahl aufaddiert); Wear-Verzeichnis = 37 XML-Dateien. Einzelzahlen der Doku (33/36/6/7/12) stimmen mit `@Test`-zählungen überein.

## Gaps und Limitierungen

- **Nicht ausführbar in dieser Session:** Gradle-Testlauf, `python3 scripts/ui-guardrails.py`, `git diff --check`, `git status`. Diese Checks sind der gelieferten Evidence entnommen, nicht wiederholt. Ohne Shell gibt es auch keine Datei-Mtimes – die Aussage „XML-Zeitstempel nach der letzten Source-Edit" konnte ich nicht unabhängig verifizieren (die XML-Namen passen aber zum aktuellen Quellstand).
- Keine Geräte-/Hardware-Validierung; das Einheitenwechsel-Verhalten ist nur per JVM (Robolectric) belegt.
- Die Wear-Summe von 419 Tests habe ich nicht aufaddiert (nur 37 Klassen und 28/28 der neuen Klasse in beiden Flavors geprüft); die Mobile-Summe ist vollständig nachgerechnet.
- Die Semantik von `unit == 2` als mg/dL stützt sich auf die Codebasis-Konvention, nicht auf eine explizite Spezifikation.
- Das Restrisiko aus Befund 7 ist theoretisch (veralteter UI-Draft); ein reales Fehlerbild habe ich nicht belegt.

Verdict: PASS