# jugglucong — Produktspezifikation

<!-- vibe-guide:generated -->
Status: Entwurf aus dem Projektassistenten. Offene Abschnitte sind mit „Noch offen“ markiert.
Sprache: Deutsch

## Product goal

JugglucoNG (repository `jugglucong`) is an experimental continuous glucose monitoring (CGM) app for Android phones and Wear OS watches, forked from Juggluco. It is not a medical device and is not clinically validated; users are told to verify clinically significant readings with the manufacturer's official system or another appropriate method.

**Problem:** People with diabetes need to see their current glucose, how it is changing, how fresh the reading is, and active alerts at a glance, during daily activity and overnight. Different sensor brands, multiple or overlapping sensors, remote follower sources, and separate phone/watch surfaces otherwise fragment this into inconsistent tools. Treatment and history review (meals, insulin, dose calculation) is a separate task that also needs to stay consistent with the monitored data.

**Purpose and benefit (documented in `PRODUCT.md`, `README.md`):** JugglucoNG brings CGM into one app with direct connections to multiple sensor families (e.g. FreeStyle Libre, Dexcom, CareSens Air, Sibionics, AiDex, iCan, Medtrum, among others listed in the README), support for running multiple compatible sensors at once, and following remote sources (Nightscout and the HTTP API). Users get current glucose with trend and freshness, alerts, history/statistics and charts across phone, notification, widget, overlay and watch. Beyond monitoring, the app offers a treatment journal with IOB/eIOB/COB, on-device predictive simulation, a custom alarm engine, bidirectional Nightscout integration, local data export/import, and sharing/integration paths (phone-to-phone cloning, `glucodata`-style broadcasts, Health Connect, an outbound API). Data stays local by default; sharing is opt-in. Sensor-specific requirements and manufacturer-service dependencies remain visible where they matter.

## Audience and use

Primary users are people with diabetes following glucose throughout the day on an Android phone or Wear OS watch. Caregivers and family members can follow shared readings; DIY integrators connect the app to Nightscout, other apps, or their own tools. Other groups, professional use, demographics, and usage frequency are UNKNOWN.

Use centers on quick checks during daily activities and overnight, with background monitoring across the dashboard, watch, notifications, widgets, overlay, or always-on display where supported. Adding, replacing, and overlapping sensors is routine; followers use a shared source such as Nightscout or a mirrored phone. History review—charts, reports, meal and insulin journal entries—is separate. The app is experimental, not a medical device; users must verify clinically significant readings and treatment decisions independently.

## Functional scope

Give me a short answer in english

## Out of scope

Give me a short answer in english

## Target environment

Give me a short answer in english

## Quality and acceptance

Give me a short answer in english

## Locked decisions

_Noch offen – im Projektassistenten ergänzen._

## Open questions

_Noch offen – im Projektassistenten ergänzen._
