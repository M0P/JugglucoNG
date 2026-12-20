# Review T3 – Tests für T2 (Runde 1)

**Prüfbasis:** `TICKET-T3.json` (Fassung 5, gelesen), kompletter Testcode `RearmMarginUnitTests.kt` (1247 Zeilen), `docs/features/T3.md`, `docs/features/T2.md` als Vertragsreferenz, Baseline unter `.../jugglucong-T3-ljeuecjh-baseline`. Kein Code geändert, keine Tests gestartet.

## Befunde

**Required: keine.**

**Optional:**

1. **Fall 12 prüft gegen Konstanten statt gegen die Ticketzahlen.** `RearmMarginUnitTests.kt:996-1027` erwartet `AlertDefaults.THRESHOLD_/FORECAST_REARM_MARGIN_*`; die Zusicherung um 1035-1046 würde eine Regression der Konstanten selbst (z. B. Forecast = 10) nicht bemerken. Die im Ticket genannten Literale 10/0,6 und 20/1,1 zusätzlich (oder stattdessen) zu prüfen, würde den Vertrag unabhängig pinnen. Aktuell sind die Konstanten laut `AlertConfig.kt:330,338` korrekt (20 bzw. 10).
2. **Rückweg des Sync-Rundlaufs nur schwach als angewendet belegt.** `RearmMarginUnitTests.kt:1158` und `:1199` prüfen `appliedBack > 0`. `WearAlertConfigSync.apply` (`WearAlertConfigSync.kt:330-340`) zählt jede verarbeitete Config, und `currentSnapshot()` enthält alle Typen – eine still fehlgeschlagene VERY_LOW-Verarbeitung würde die kanonische Zusicherung danach vakuumieren. `assertEquals(snapshot.configs.size, appliedBack)` (oder ein Nachbarfeld-Nachweis) wäre schärfer. Die Hin-Richtungen sind dagegen stark, weil ihr Snapshot nur eine Config enthält.
3. **Fall 16 „beide UI-Maxima" ist ein Test, nicht zwei.** `RearmMarginUnitTests.kt:948-989` deckt mmol- und mg/dL-Maximum gemeinsam ab; TICKET Fall 16 sagt „je als eigener Test". Inhaltlich vollständig, formale Auslegungssache; `docs/features/T3.md:43` bildet es als ein Item ab.
4. **Verifikationsbefehl für Wear abgekürzt.** `docs/features/T3.md:79-82` dokumentiert die `--tests`-Filter nur für Mobile und kommentiert beim Wear-Task „# same --tests list". Für exakte Reproduzierbarkeit die Wear-Filter ausschreiben. Reiner Doku-Nit.

## Verifiziert

- **Abdeckung:** Alle 16 Pflichtfälle sind zugeordnet; jede in `docs/features/T3.md:26-43` genannte Testmethode existiert real. 33 `@Test` = 24 Baseline + 9 neue (`:781, :826, :871, :912, :948, :991, :1049, :1126, :1225`); `WearAlertConfigSyncTests` 6, `ArchitectureGateTests` 7 → 46 je Flavor.
- **Nur erlaubte Dateien:** `WearAlertConfigSyncTests.kt` und `ArchitectureGateTests.kt` wurden vollständig gegen die Baseline gelesen und sind identisch (489 bzw. 175 Zeilen); im Alerts-Paket sind die Dateilisten von `src/main` und `src/test` gleich; `docs/features/` enthält nur neu `T3.md`. Die bestehenden 24 Tests sind unverändert, außer Helper (`:130-146`) und Import (`:22`); `AlertConfig.kt:166` belegt Default 15, die Helper-Änderung ist verhaltensneutral. Robolectric-Setup (`:38-49`: `TestApplication`, `NativeAlarmSink`-Shadow, `@Config sdk=[34]`) unverändert.
- **Testqualität:** Seeds korrekt abweichend (`:791` 53 nur bei 3,0 mmol, `:833` 53 nur bei 54 mg/dL); Rollback vergleicht Keys, Werte und Typen (`:1077, :1094-1098, :1099, :1120`); Rundlauf nutzt echtes `currentSnapshot()` (`:1147, :1188`); Kontrast 1,1 → 0,6 ergibt 11 (`:1207-1222`); Fall 15 über das Nachbarfeld Snooze 25 (`:1234, :1244`); Fall 14 in beiden Richtungen. Volumen `+476/−1` ist mit 772 → 1247 Zeilen konsistent.
- **Doku:** 33/6/7, 46, Testnamen und Zuordnung stimmen mit dem Code überein.
- **Limitationen:** JUnit-XMLs sind im Worktree nicht vorhanden (`Common/build/test-results/**` leer/nicht vorhanden); das 46/0-Ergebnis ist übernommene Evidenz, nicht von mir reproduziert. Ohne Shell in dieser Session konnte ich keinen `git diff` fahren; die Byte-Gleichheit der beiden namentlich genannten Testdateien und die Dateisätze habe ich direkt geprüft, für Produktionsdateien außerhalb der gelesenen Pfade stützt sich die Aussage auf die vom Koordinator verifizierte `git status`-Evidenz (nur zwei Einträge).

Verdict: PASS
