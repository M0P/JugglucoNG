# Unabhängiges Review — Arbeitspaket T2 (Rearm-Margin)

## Zusammenfassung

Geprüft wurde der vollständige uncommitted Change Set gegen `033392cc3`: 5 geänderte Dateien (`AlertRepository.kt`, `WearAlertConfigSync.kt`, `WearAlertConfigSyncTests.kt`, `docs/features/B1.md`, `TICKET-T2.json`-unverändert) plus die neue `docs/features/T2.md` und die neue Testdatei `RearmMarginUnitTests.kt`. Der Diff wurde mangels Shell-Zugriff über die Baseline-Kopie `jugglucong-T2-ilc9v787-baseline` rekonstruiert; die vom Koordinator gemeldete Dateiliste stimmt damit überein.

**Befunde: 0 Required, 0 Optional/Nice-to-have.** Kein inhaltlicher Fehler, keine geschwächten Checks, keine Verletzung der „Nicht ändern"-Grenzen gefunden.

## Akzeptanzkriterien (Status)

| # | Kriterium | Status | Evidenz |
|---|-----------|--------|---------|
| 1 | Kein Pfad schreibt Altschlüssel; kein Drift | **PASS** | `AlertRepository.kt:90` (nur Definition), `:113` (nur `prefs.contains`/`getFloat`). Grep über alle Dateitypen zeigt keine `put*`/`remove` auf `alert_<id>_rearmMargin`; Migration (`REARM_MARGIN_UNIT_MIGRATION_KEY`, `ensureRearmMarginUnitMigration`, Flag) vollständig entfernt. Drift-Schutz: Guard `:651`, Lesen ohne Rückschreiben `:102-138`, Sync `:287-299`. Tests `RearmMarginUnitTests.kt:199-215, 284-312, 612-643, 689-728`. |
| 2 | Ticketregeln 1–7 | **PASS** | Neuer Int-Key `:92`; Rundung genau einmal beim Schreiben `:656-659` (`Math.round(display × (mmol ? 18.0182 : 1))`); `null` entfernt nur neuen Key `:649-650`; Guard `:651-655`; Leselogik `:102-138` inkl. 0/mehrdeutig/>3/NaN/negativ/Obergrenze; Obergrenze `:32-33`; `prefs`-Getter `:48-49` unverändert; Reflection-Liste `WearAlertConfigSyncTests.kt:31-43` (nur `rearmMarginUnitMigrationDone` entfernt, Feld in `AlertRepository` entfernt). |
| 3 | Nicht ändern | **PASS** | `encode`/`decode`, `convertDisplayUnit` (`WearAlertConfigSync.kt:102-264, 270-279`), Wire-Format, `AlertConfig`, Evaluator, `AlertRuntimeManager`, Defaults, UI-Logik und andere Felder sind byte-identisch zur Baseline (nur `resolveRearmMargin` neu + eine Zeile in `resolveForTarget`). |
| 4 | Zwei Auslegungen | **PASS** | Siehe eigener Abschnitt; beide erfüllen das Ticket (b ist eine begründete, wirksame Präzisierung). |
| 5 | Testqualität | **PASS** | 24 `@Test`-Fälle (gezählt), abdecken alle Regeln inkl. Encoder/Decoder-Roundtrip über die unveränderten `WearAlertConfigSyncTests` (6 Fälle, nur Reflection-Zeile entfernt — bestätigt durch durchgängigen 1-Zeilen-Offset aller Testmethoden). Keine Assertions abgeschwächt: `convertsDisplayUnitFieldsOnlyWhenUnitsDiffer` erwartet weiter `11f` für `0.6 mmol → mg/dL` (`:337`), da `existingDisplay = null`; gültig. |
| 6 | Doku-Konsistenz | **PASS** | `T2.md:73` Range `0f..3f / 0f..50f` stimmt mit `AlertSettingsScreen.kt:1242`; `:57/:63/:65` Grenzen 54.0546/3.0 stimmen mit Code; `:82` `resolveRearmMargin` vorhanden; `:90-95` Apply-Pfad bestätigt durch `MessageReceiver.kt:66-67` (`if (isWearable) …onState(data)`), `push()/pushTo()` mit `if (Applic.isWearable) return`; `:129-154` Testzahlen (24/6/7, 368) entsprechen Koordinator-Evidenz. `B1.md:25-28` Superseded-Hinweis korrekt (nur 5 Zeilen hinzugefügt). |
| 7 | Gefahr-Klasse / Float-Fallen | **PASS** | Kein stilles Verhalten jenseits des Ticketumfangs: Evaluator/Defaults unverändert, Hysterese-Werte bleiben physikalisch identisch (Legacy-Float wird ungerundet gelesen, kanonischer Int ganzzahlig). Float-Gleichheit im Guard geprüft: UI-Quantisierung `ThresholdSlider` (`AlertSettingsScreen.kt:1519`: `round(v/step)*step`, Schritt `0.1f`/`1f`) und `roundToTenth` (`AlertRepository.kt:140`: `Math.round(v*10f)/10f`) liefern für das 0,1-/Ganzzahl-Raster dieselben Float-Bitmuster (z. B. `6/10f == 6f*0.1f == 0.6f`); Wire-Parse (`toFloatOrNull`) reproduziert `0.6f` exakt. Reflektion: nur Entfernen eines Feldes, Liste konsistent, keine `NoSuchFieldException`. |

## Befunde

### Required
Keine. Insbesondere:
- kein Schreibpfad auf den Altschlüssel (Grep über `Common/src` und Docs bestätigt),
- kein nachweisbarer Drift in Lesen/Schalten/unabhängigem Speichern/Sync (Tests `:148-312`, `:612-643`, `:689-728`),
- keine geschwächten bestehenden Assertions, kein ABI-/Wire-Format-Bruch.

### Optional (Nice-to-have)
Keine mit inhaltlichem Fehler. Hinweis ohne Befundcharakter: `docs/architecture/direction.md §8.3` verlangt vollständige Maintainer-Prüfung für Alert-Hysterese; das Ticket selbst ist die entsprechende freigegebene Vorgabe (Fassung 5 nach Maintainer-Zusage), und `T2.md:160-163` weist darauf hin — kein Review-Blocker.

## Prüfung der zwei Auslegungsentscheidungen

**(a) Guard-Basis = effektiver Anzeigewert inkl. Typ-Default bei leerem Store — erfüllt das Ticket, nicht verletzt.**

Code: `saveToPrefs` `AlertRepository.kt:608` berechnet `effective = readRearmMargin(config.type, AlertDefaults.defaultConfig(config.type, isMmol).rearmMargin)`; Guard `:651` vergleicht `effective == config.rearmMargin`.

Begründung: Würde man den Guard strikt nur auf einen *tatsächlich gespeicherten Wert* anwenden, so würde eine unabhängige Speicherung im mmol-Modus ohne vorhandenen Key den Default `0.6` als `Int 11` materialisieren; nach Wechsel nach mg/dL läse man 11 statt 10 — genau das vom Ticket in Akzeptanz und Regel 3 verbotene „10 → 11"-Muster durch „unabhängiges Speichern". Das Einbeziehen des Defaults ist daher notwendig, um Akzeptanzkriterium 1 zu erfüllen, und deckt sich mit Regel 4 („Erst eine neue Eingabe erzeugt den neuen Schlüssel"): das Speichern des unveränderten Defaults ist keine neue Eingabe. Die von `T2.md:99-106` dokumentierte Konsequenz (kein Key, observational identisch) ist korrekt und durch `RearmMarginUnitTests.kt:218-242` verifiziert. **Kein Befund.**

**(b) Obergrenze ungerundet 54,0546 statt `round(…)=54` — erfüllt das Ticket (Präzisierung), kein Verstoß.**

Code: `AlertRepository.kt:32-33` `MAX_REARM_MARGIN_CANONICAL_MGDL = maxOf(50f, 3f*18.0182f) = 54.054599f`.

Begründung: Für den neuen Int-Key ist die Differenz wirkungslos — alle Schreibwerte sind ≤ 54 (`round(3,0×18,0182)=54`, `round(50×1)=50`), beide Schranken akzeptieren 54 und verwerfen ≥ 55 (`RearmMarginUnitTests.kt:353-397`). Für den Legacy-Float-Key ist einzig der Wert `54.0546` (B1-migrierter mmol-Maximalwert) betroffen: mit der ticketliteralen Schranke 54 würde `54.0546 > 54` → Default + Warnung, d. h. ein gültiger am mmol-Maximum gesetzter Wert ginge nach dem Wechsel nach mg/dL verloren. Genau das verbietet aber Regel 5 ausdrücklich („Ein gültiger, in mmol/L gesetzter Maximalwert darf nach einem Wechsel nach mg/dL nicht als unplausibel verworfen werden"). Zudem „deckt" die gerundete 54 das zweite UI-Maximum (54,0546 mg/dL) rechnerisch *nicht* ab, die ungerundete hingegen schon. Die Implementation löst damit einen Widerspruch zwischen Formel und Intent clause des Tickets zugungsten des erklärten Ziels auf; `T2.md:74-78` legt das offen dar. Sie ändert kein Verhalten jenseits des Ticketumfangs und ist durch `RearmMarginUnitTests.kt:573-592` getestet. **Kein Befund** — allenfalls maintainersichtige, bereits dokumentierte Abweichung vom Wortlaut der Formel.

## Reviewte Revision / Grenzen

- Revision: Branch `feature/m0p/t2`, HEAD `033392cc3`, uncommitted Arbeitsbaum; Baseline `jugglucong-T2-ilc9v787-baseline` als Vergleichsbasis.
- Selbst geprüft: vollständiges Lesen beider Versionen von `AlertRepository.kt` und `WearAlertConfigSync.kt`, der neuen Testdatei (24 Fälle), beider Versionen von `WearAlertConfigSyncTests.kt` (Reflektion + Methoden-/Zeilen-Offset), `T2.md`, `B1.md` (je current/baseline), `TICKET-T2.json`, `.greptile/rules.md`, einschlägiger `AGENTS.md`/`direction.md §8.3`, UI-Slider-Code (`AlertSettingsScreen.kt:1242, 1482-1534`), `MessageReceiver.kt:66-67` sowie repo-weite Greps auf `rearmMargin`/Migrationsmarkern.
- Übernommen (nicht wiederholt, wie vorgegeben): finaler Testlauf je Flavor (BUILD SUCCESSFUL; 35 Suites / 368 Tests / 0 Failures / 0 Errors; 24/0, 6/0, 7/0), `python3 scripts/ui-guardrails.py` Exit 0, `git diff --check` clean, UI-Maxima-Verifikation.
- Grenzen: Shell/Git-Kommandos waren in dieser read-only Review-Sitzung nicht erlaubt (`permission.rejected`); der Diff wurde daher aus der Baseline rekonstruiert statt per `git diff`. Die 1-Zeilen-Offsets in `WearAlertConfigSyncTests.kt` und 5-Zeilen-Offsets in `B1.md` bestätigen die vom Koordinator beschriebenen Minimaländerungen; ein byte-exakter Gesamtdiff wurde nicht ausgeführt. Kein Hardware-/Geräte-Test (vom Ticket nicht gefordert).

Verdict: PASS
