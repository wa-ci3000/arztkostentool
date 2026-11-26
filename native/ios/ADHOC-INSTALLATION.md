# Arztkosten auf 1–3 iPhones installieren (Ad-hoc, ohne App Store)

Das Repository enthält den GitHub-Actions-Workflow **iOS Ad-hoc IPA**. Er erstellt die signierte Datei `Arztkosten-iPhone-AdHoc.ipa` für die registrierten iPhones und stellt sie im **privaten GitHub Release** `ios-adhoc` bereit.

## 1. Geräte bei Apple registrieren

Für jedes iPhone die **UDID** feststellen, z. B. auf einem Mac: iPhone per Kabel verbinden, in **Finder** das iPhone auswählen, auf die Seriennummer klicken und die angezeigte UDID kopieren.

Im Apple Developer Account unter **Certificates, Identifiers & Profiles → Devices** die 1–3 iPhones registrieren.

## 2. Einmalig Ad-hoc-Profil erstellen

Unter **Identifiers** muss ein iOS App ID für die Bundle-ID `de.arztkosten.app` bestehen. Danach unter **Profiles → + → Ad Hoc (iOS)** ein Profil für genau diese Bundle-ID anlegen; die 1–3 Geräte und ein **Apple Distribution** Zertifikat auswählen. Profil als `.mobileprovision` herunterladen.

Die vorhandenen Secrets `CSC_LINK` und `CSC_KEY_PASSWORD` werden nur dann direkt für die iPhone-Signierung verwendet, wenn das dort hinterlegte P12 tatsächlich ein **Apple Distribution** Zertifikat **inklusive privatem Schlüssel** ist. Ein **Developer ID Application** Zertifikat für macOS ist NICHT gültig.

Falls nötig in GitHub Actions Secrets zusätzlich setzen:
- `IOS_DISTRIBUTION_CERT_BASE64`: Base64 des Apple-Distribution-**P12**.
- `IOS_DISTRIBUTION_CERT_PASSWORD`: Passwort des P12.
- **`IOS_ADHOC_PROFILE_BASE64`**: Base64 der geladenen Ad-hoc-`.mobileprovision` Datei.

Base64 unter macOS in Zwischenablage kopieren:
```sh
base64 -i "/Pfad/zur/Arztkosten.mobileprovision" | tr -d '\n' | pbcopy
```
Die P12 lässt sich analog kodieren. Geheimnisse **nur in GitHub Secrets**, nicht in Tickets oder Chatnachrichten, speichern.

## 3. Signierte IPA bauen

1. Repository **Actions → iOS Ad-hoc IPA → Run workflow → Run workflow**.
2. Bei erfolgreichem Lauf steht die IPA unter **Releases → Arztkosten – iPhone Ad-hoc IPA**. Falls das Artifact-Quota erreicht ist, funktioniert der Download weiterhin aus dem privaten Release.
3. iPhone an einen Mac anschließen. IPA mittels **Apple Configurator** auf dem registrierten iPhone installieren (oder eine von Apple unterstützte Gerätemanagement-/Installationsmethode nutzen).

Die App ist nicht für fremde, nicht registrierte iPhones signiert. Wenn ein weiteres iPhone hinzugefügt wird, muss das Ad-hoc-Profil neu erstellt und die IPA neu gebaut werden.

**Wichtig:** Für persönliche iPhone-Installationen werden `APPLE_ID` und `APPLE_APP_SPECIFIC_PASSWORD` **nicht** benötigt; sie werden im Ad-hoc-Workflow nicht eingesetzt. Das ist Absicht: Apple ID Passwörter werden nicht für Code-Signierung missbraucht.

Die GitHub Actions prüfen Team-ID, App-ID, Geräteanzahl, Ablaufdatum und Zertifikatsübereinstimmung, bevor sie signieren. Keine Zugangsdaten werden in Build-Artefakte geschrieben.
