# Arztkosten – native iOS- und Android-App

Zwei **getrennte native Apps**, keine gemeinsame Web-/Expo-Hülle:

- **Android:** `native/android` (Kotlin, SQLite, Google ML Kit Text Recognition v2 **gebündelte On-Device-Bibliothek**)
- **iOS:** `native/ios/Arztkosten.xcodeproj` (SwiftUI, Apple Vision OCR auf dem Gerät)

## Funktionsumfang
- Arztrechnungen erfassen: Systemkamera oder Bildergalerie
- OCR erkennt Zahlbeträge lokal, Ergebnis bleibt manuell korrigierbar
- Beihilfe-/PKV-Anteile individuell, Standard 50 % Beihilfe / 50 % PKV
- Datum der Einreichung standardmäßig heute
- Teilzahlungen für Beihilfe und PKV getrennt buchen oder korrigieren
- Übersicht: bisher erhaltene und noch offene Summen sowie Rechnungsdetails
- Daten und Fotos auf dem Gerät gespeichert. **Kein Online-Einreichen.**

## Android-APK
Die GitHub Action [Android APK](https://github.com/wa-ci3000/arztkostentool/actions/workflows/android-apk.yml) erzeugt eine installierbare Debug-APK als Artefakt. Der Workflow stoppt, wenn die APK Internet- oder CAMERA-Berechtigung fordert. Für die Systemkamera ist kein eigener CAMERA-Zugriff nötig: der externe Kamera-Intent wird mit FileProvider gestartet. Die Fotoauswahl nutzt den Android-Dateiauswahldialog und liest Bilddateien als Stream in den privaten App-Speicher.

**Update-Hinweis:** Die Debug-Signatur von GitHub Actions ist nicht für stabile Updates vorgesehen. Bei unterschiedlichen Signaturen lässt sich eine ältere APK nicht direkt aktualisieren. Vor einer Deinstallation unbedingt lokale Daten sichern, da diese dabei gelöscht werden. Für dauerhafte Installation ist ein eigenes stabiles Release-Signing einzurichten.

## iOS
Öffne `native/ios/Arztkosten.xcodeproj` in Xcode (iOS 17+), wähle dein Signing Team und baue die App. Das Xcode-Projekt wird in der Action [iOS Xcode Build Check](https://github.com/wa-ci3000/arztkostentool/actions/workflows/ios-check.yml) für den Simulator ohne Signatur kompiliert.

## OCR und Datenschutz
Die OCR verwendet keine öffentliche KI-API, keinen OCR-Webdienst und keine Cloud-Inferenz. Die Android-APK ist über eine CI-Prüfung explizit **ohne INTERNET-Berechtigung** gebaut. Auf iOS nutzt die App den Vision-Framework-Textscanner, ohne Netzwerkaufrufe.

Da Arztbelege Gesundheitsdaten enthalten, sind Geräteverschlüsselung, Bildschirmsperre und sichere Backups wichtig. Eine zusätzlich verschlüsselte App-Datenbank bzw. gesonderte Schlüsselverwaltung ist noch nicht implementiert. Rechnungen werden nicht automatisch bei Beihilfe oder PKV eingereicht.

## Tests
- Android Gradle Debug Build: erfolgreich, inklusive Berechtigungsprüfung.
- iOS Simulator Xcode Build: erfolgreich.
- Kamerafunktionen und Fotogalerie auf **echten Geräten** wurden noch nicht manuell durchgetestet. Der ursprüngliche Android-Berechtigungsfehler wurde behoben; robustere Fehlerbehandlung und eine speicherschonende Bildvorschau sind integriert.

## Design
Neues UI mit navy/teal-Karten, getrennten Erstattungsmetriken, Dashboard und übersichtlicher Erfassung. Eine exakte Rekonstruktion von wa-ci.de ist ohne verifizierbare visuelle Website-Vorlage noch nicht möglich.
