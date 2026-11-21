# Arztkosten – PKV & Beihilfe

Mobile App für **Android und iOS** mit Expo / React Native. Rechnungen fotografieren oder aus der Galerie wählen, Betrag per gerätebasierter Texterkennung vorschlagen lassen, Beihilfe/PKV aufteilen und den Erstattungsstatus verfolgen.

## Funktionen
- Foto aufnehmen oder Bild auswählen, lokale OCR (keine Übertragung an einen OCR-Server)
- Erkannter Betrag **immer manuell prüf- und korrigierbar**
- Beihilfeanteil einstellbar, Standard **50 %**; PKV erhält den Rest
- Einreichdatum standardmäßig heute, manuell änderbar (Format YYYY-MM-DD)
- Beihilfe und PKV unabhängig als erstattet/offen markieren
- Übersicht: eingereicht, erhalten und offen, jeweils nach Kostenträger
- Speicherung in lokaler SQLite-Datenbank; Rechnungsfotos im privaten App-Verzeichnis

## Entwicklung
Voraussetzung: Node.js LTS, Android Studio bzw. macOS mit Xcode.

```bash
npm install
npx expo install --fix
npm run android  # Android-Emulator / Gerät
npm run ios      # nur macOS mit Xcode
npm run typecheck
npm test
```

**Wichtig:** Die OCR-Bibliothek benötigt nativen Code. Deshalb **nicht Expo Go**, sondern einen Development Build verwenden. Die Paketversionen sind Ausgangswerte und müssen beim Installieren mit der gewählten Expo-SDK-Version abgeglichen werden.

## Datenschutz und Grenzen
Gesundheits- und Rechnungsdaten bleiben auf dem Gerät; keine Anmeldung und keine Cloud-Synchronisation. Gerät mit PIN/Biometrie schützen und sichere Geräte-Backups berücksichtigen. Eine zusätzliche Verschlüsselung der lokalen Datenbank ist noch nicht implementiert. OCR kann falsche Beträge erkennen; immer prüfen. Die 50:50-Aufteilung ist eine Planungshilfe und berücksichtigt keine Selbstbehalte, Höchstsätze, Kürzungen oder Teilzahlungen. Das Markieren als „erstattet“ bedeutet in dieser Version vollständige Erstattung des berechneten Anteils. Ein Versand an PKV oder Beihilfe erfolgt **nicht** automatisch: „Einreichdatum“ dokumentiert die externe Einreichung.

## Status
Erste MVP-Implementierung. Vor produktiver Nutzung auf realen Android-/iOS-Geräten bauen, testen und Datenschutz-/Sicherheitsprüfung durchführen.
