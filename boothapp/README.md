# Videobooth app (tablet)

De app voor de booth: groene knop, camera start via de Arduino, intro, vragen, afsluiting,
10 seconden aftellen en de camera stopt. Volledig offline.

GitHub bouwt de app automatisch. Het bestand staat onder **Releases → Videobooth app (laatste versie) → `videobooth.apk`**.
Nieuwe versies installeren gewoon over de oude heen (vaste sleutel `booth.keystore`).

## Installeren op de tablet

Nodig: een laptop met [Android platform-tools](https://developer.android.com/tools/releases/platform-tools) (adb) en een USB-C kabel.

1. **Tablet resetten en inrichten zonder Google- en zonder Samsung-account.** Wifi mag tijdens het inrichten aan.
   Met een account erop weigert Android de kioskmodus.
2. **Nederlandse stem** (zolang er nog geen eigen audio is): Instellingen → Algemeen beheer → Tekst-naar-spraak,
   kies de Google- of Samsung-engine en download Nederlands. Daarna mag wifi uit.
3. **USB-foutopsporing aan:** Instellingen → Over tablet → Software-informatie → 7× op Buildnummer tikken.
   Dan Instellingen → Ontwikkelaarsopties → USB-foutopsporing aan.
4. Tablet aan de laptop, toestemming geven op de tablet, en op de laptop:
   ```
   adb install -r videobooth.apk
   adb shell dpm set-device-owner nl.videobooth.booth/.BoothAdminReceiver
   ```
   De tweede regel moet eindigen met `Success`. Dan is de app afgesloten (kiosk): geen Home, geen terug,
   start vanzelf na een herstart.
5. Open de app. Tik 5× snel op **MEO · VIDEOBOOTH** linksboven, pincode **1234** → beheerscherm.
   - **Toegang tot bestanden geven** (eenmalig), zodat de map `Documents/Videobooth` werkt.
   - **Pincode wijzigen.**
   - Nog geen Arduino? Zet **Demo zonder Arduino** aan om het hele verloop te proberen.
6. USB-foutopsporing mag daarna weer uit.

Een update installeren: stap 4, alleen de eerste regel (`adb install -r`), of het APK op de tablet openen
via het beheerscherm → Android instellingen.

## Vragenpakketten

In `Documents/Videobooth/pakketten/` op de tablet. Elke map is een pakket met `pakket.txt` en optioneel audio
(`intro.mp3`, `vraag1.mp3`, …, `nogklaar.mp3`, `afsluiting.mp3`). Zonder audio leest de tablet de tekst voor.
Uitleg staat in `LEESMIJ.txt` in die map. Kies het pakket in het beheerscherm.

## Logboek

`Documents/Videobooth/logboek/JJJJ-MM-DD.csv`: per sessie de tijd van elke vraag, ook in seconden vanaf het
moment dat de camera opnam. Handig om de clips in de montage te koppelen.

## Storingscodes

| Code | Betekenis |
|------|-----------|
| E1 | Camera start niet (geen opnamelampje gezien) |
| E2 | Arduino niet verbonden |
| E3 | Camera stopte onverwacht (kaart vol, te warm) |
| E4 | Camera stopt niet |

Onderaan het storingsscherm staat **Medewerker: opnieuw proberen**.

## Kiosk weer opheffen

Beheerscherm → **Device owner opheffen**. Pas daarna kun je de app verwijderen.
