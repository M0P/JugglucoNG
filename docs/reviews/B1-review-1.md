# Review B1 – Alert-Rearm-Margin & Delivery-Owner

**Methode/Hinweis:** Read-only-Prüfung der Arbeitsbaum-Dateien. In dieser Umgebung steht kein Shell-Tool zur Verfügung, daher konnte ich `git status/diff` und die Testläufe nicht selbst ausführen; die vom Koordinator belegten Testergebnisse (je Flavor 45 Suites / 442 Tests / 0 Failures) nehme ich als externe Evidenz, nicht als eigene Messung.

## Bestätigt

1. **Einheiten-Semantik:** `Applic.unit` wird aus `Natives.getunit()` gesetzt (`Applic.java:122`, `nums/numio.java:188`); `unit == 1` bedeutet mmol/L (`Notify.java:145-151`: `%.1f` + `mmolL`; viele weitere Stellen). Faktor `18.0182` ist konsistent mit `GlucoseFormatter.MGDL_PER_MMOL` und `WearAlertConfigSync`.
2. **Konvertierung:** Lesen mg/dL→Anzeige mit Rundung auf 0,1 mmol (`AlertRepository.kt:87-104`); Schreiben Anzeige→mg/dL (`:662-672`). `0f` bleibt 0, nicht-finite Werte fallen auf den Default, Negative werden auf 0 gekappt. Richtung und Faktor sind korrekt.
3. **Migration:** `alert_rearm_margin_unit_v1` wird in demselben Edit wie alle Werte geschrieben (`:116-161`), einmalig, idempotent; kein Doppel-Konvertieren, da nur `saveToPrefs` schreibt und die Werte kanonisch sind. Synchronisation (`WearAlertConfigSync.resolveForTarget`, `:270-299`) übergibt Anzeigeeinheiten und wird erst in `saveToPrefs` kanonisert – keine Doppelkonvertierung.
4. **Keine Rohzugriffe:** Im Produktivcode ist `alert_<id>_rearmMargin` ausschließlich in `AlertRepository` referenziert (Grep über `Common/src`); UI (`AlertSettingsScreen.kt:1240-1243`) und Sync arbeiten mit `AlertConfig`-Anzeigewerten.
5. **Delivery-Owner:** `StandardAlertSelection.deliveryOwner` (`StandardAlertSelection.kt:7-13`) wählt zuerst den priorisierten, feuerbereiten Typ, sonst den ersten aktiven fürs Bookkeeping; `AlertRuntimeManager.kt:340-344` nutzt das. Kein zuvor feuernder Alarm geht verloren, da der erste aktive Typ bei Eligibility unverändert gewinnt. Die Night-Szenario-Logik (3.2/10.0 stuck, 4.0/0.6 frisch, 3.9 mmol → LOW) ist im Test nachvollzogen (`RearmMarginUnitTests.kt:288-332`).

## Befunde

- **F1 – Mittel – kein Blocker:** `docs/features/B1.md:48-50` behauptet, Thresholds seien unit-sicher und nur die Margin sei in Anzeigeeinheiten gespeichert worden. Für `PERSISTENT_HIGH` trifft das nicht zu: threshold wird roh in Anzeigeeinheiten persistiert (`AlertRepository.kt:495` lesen, `:629` schreiben) und ist einheitenabhängig defaulted (`AlertConfig.kt:453-457`, `:300`, `:314`); die Auswertung vergleicht ihn direkt mit dem Anzeigewert (`AlertRuntimeManager.kt:696-713`). Ein Wechsel mg/dL→mmol kann damit `PERSISTENT_HIGH` (180 → 180 mmol) faktisch stumm schalten. Das ist vorbestehend und nicht durch diesen Fix verursacht, aber die Doku sollte es als Grenze nennen (das Ticket nennt diese Defektklasse explizit).
- **F2 – Niedrig – kein Blocker:** Clamp-Asymmetrie: `MAX_REARM_MARGIN_MGDL = 50` (`AlertRepository.kt:26-27`, `:95-100`) lehnt einen legitimen mmol-Maximalwert ab: 3,0 mmol = 54,05 mg/dL > 50 → im mg/dL-Modus fällt die Anzeige auf 10 mg/dL zurück. Sicherheitsrichtung ist unkritisch (kleinerer Hysterese-Default), aber der Roundtrip gilt an der Grenze nicht. Zusätzlich ist der UI-Bereich `0..3 / 0..50` (`AlertSettingsScreen.kt:1242`) als Literal dupliziert.
- **F3 – Niedrig – kein Blocker:** Migrations-Heuristik `raw > 3` (`AlertRepository.kt:139-148`) interpretiert ein legacy mg/dL-Kleinwert (z. B. 2 mg/dL) im mmol-Modus als 2 mmol (bis 3 mmol). Das kann das Clearing verzögern, aber – dank Selection-Fix – nicht mehr dauerhaft alle Alarme blockieren. Dokumentiert ist nur der umgekehrte Fall (`B1.md:70-72`).
- **F4 – Niedrig – kein Blocker:** Der Test `legacyMgDlMarginInMmolModeIsMigratedToCanonicalMgDl` (`RearmMarginUnitTests.kt:133-148`) beweist den `> 3`-Migrationszweig nicht eindeutig: Der Lesepfad (10 / 18,0182 → 0,6) und der nachfolgende Default-Threshold-Save erzeugen dieselben assertierten Werte, selbst wenn dieser Zweig ein No-op wäre. Der `≤ 3`-Zweig ist dagegen echt abgedeckt (`:159-170`). Nicht-finite/negative gespeicherte Werte und die Clamp-Logzeile haben keinen Test.
- **F5 – Niedrig – kein Blocker:** `Notify.refreshRetryReading` wird jetzt nur noch für den feuerbereiten Owner aufgerufen (`AlertRuntimeManager.kt:346`); eine Retry-Session eines höher priorisierten, aber nicht feuerbereiten Typs wird nicht mehr aktualisiert, solange ein niederer Typ liefert (`Notify.java:2065-2073`). Kein Safety-Regress erkennbar, aber eine ungetestete Verhaltensänderung.

## Projektregeln

Kleinster kohärenter Eingriff in den Alert-Code, keine neue Abhängigkeit, keine Architekturgrenzverletzung, keine Unterdrückung durch die Änderung selbst. Der einzige Safety-relevante Restbefund (F1) ist vorbestehend und sollte separat verfolgt werden. Keiner der Befunde blockiert den B1-Fix.

Verdict: PASS
