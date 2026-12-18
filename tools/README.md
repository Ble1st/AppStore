# Katalog signieren

Der App Store zeigt nur einen Katalog an, dessen **Ed25519-Signatur** zum fest eingebauten
öffentlichen Schlüssel passt und dessen `timestamp` nicht älter ist als der zuletzt angenommene
(Replay-Schutz). Format und Prüfregeln: `app/src/main/java/de/ble1st/appstore/data/CatalogVerification.kt`.

Installiert wird ausschließlich, was in `tools/installziele.json` steht: die sieben Suite-Apps und
Vigil. Für jede dieser Apps gilt eine Signatur-Policy (`InstallTargetPolicy` in
`app/.../data/InstallTargets.kt`):

| Signaturen | gilt für | Prüfung |
| --- | --- | --- |
| wie der App Store selbst | Betrachter, Dateimanager, Galerie, Kalender, Nachrichten, Netzwerkzeug, Telefon | Fingerabdruck des **eigenen** Store-Zertifikats, zur Laufzeit gelesen (`AppSigner`) |
| festgenagelt auf Vigils Release-Zertifikat | Vigil | `InstallTargets.VIGIL_SIGNER_SHA256` = `tools/release-fingerprint.txt` im Vigil-Repo |

Alles andere wird abgelehnt, auch ein Eintrag mit gültiger Katalog-Signatur aber fremdem Signierer.
Suite-Apps müssen deshalb mit dem Store-Schlüssel signiert sein; `tools/suite-release-secrets.sh`
legt dafür denselben Keystore in alle Suite-Repos und schreibt den Fingerabdruck als Secret
`APPSTORE_SIGNER_SHA256` dazu. Damit vergleicht der Release-Workflow jeder App ihre fertige Signatur
mit dem Store-Schlüssel (Abweichung bricht den Release ab), und der Katalog-Bau nutzt denselben
Wert für `--appstore-signer`. Die App prüft es beim Installieren ein drittes Mal – und zwar auch
dann, wenn beim Katalog-Bau kein Store-Fingerabdruck vorlag.

Der Release des App Stores selbst (`.github/workflows/release.yml`) legt ein GitHub-Release an und
prüft vorher, dass der erwartete Katalog-Schlüssel (`APPSTORE_CATALOG_PUBKEY`) wirklich im APK
steckt: Ein Store ohne eingebauten Schlüssel würde jeden Katalog verwerfen. Vigil ist die
einzige Ausnahme und bleibt auf seinem eigenen Schlüssel. Ändert sich ein Pin, ist das ein
Store-Update – keine Serverentscheidung.

Voraussetzung: `pip install cryptography` (Python 3).

## 1. Schlüsselpaar einmalig erzeugen

```sh
./tools/catalog_tool.py keygen --out-private ~/geheim/appstore-catalog.pem
```

- Ausgegeben wird der **öffentliche** Schlüssel (Base64, 32 Byte).
- Die PEM-Datei ist der **private** Schlüssel: außerhalb des Projekts aufbewahren, sichern, nie
  committen. Wer ihn hat, kann jedem Gerät beliebige Kataloge unterschieben. Geht er verloren,
  braucht es ein App-Update mit neuem öffentlichen Schlüssel.

## 2. Öffentlichen Schlüssel in den Build eintragen

Eine der drei Varianten (Reihenfolge der Auswertung):

```sh
export APPSTORE_CATALOG_PUBKEY=<Base64 aus Schritt 1>          # Umgebungsvariable
./gradlew assembleRelease -PAPPSTORE_CATALOG_PUBKEY=<Base64>   # Gradle-Property
echo "APPSTORE_CATALOG_PUBKEY=<Base64>" >> app/keystore.properties   # lokale Datei
```

Ohne Schlüssel baut Debug trotzdem (Katalog bleibt leer, die App sagt warum); **Release bricht ab**.
Optional `APPSTORE_CATALOG_MIN_TIMESTAMP` (Unix-Sekunden) anheben, damit auch frische
Installationen keine älteren Kataloge akzeptieren (Standard: 2026-09-24).

## 3. Katalog erstellen

Eintrag je APK erzeugen (SHA-256, Größe; Paketname/Version/Signierer, falls `aapt2` und
`apksigner` aus den Android build-tools im `PATH` sind):

```sh
./tools/catalog_tool.py entry galerie-12.apk --id galerie --name Galerie \
    --url https://server.example/appstore/galerie-12.apk
```

Die Einträge in eine `catalog.json` übernehmen:

```json
{
  "formatVersion": 1,
  "timestamp": 0,
  "apps": [ { "id": "galerie", "displayName": "Galerie", "packageName": "de.ble1st.galerie",
              "versionName": "1.2", "versionCode": 12, "minVersionCode": 10, "sizeBytes": 8400000,
              "sha256": "…", "signerSha256": "…", "downloadUrl": "https://…", "changelog": "## 1.2\n- …" } ]
}
```

`minVersionCode` = niedrigste Version, die noch akzeptiert wird (Schutz vor Downgrade auf bekannt
verwundbare Versionen). `signerSha256` ist Pflicht – ohne ihn installiert die App nichts.

## 4. Signieren und hochladen

```sh
./tools/catalog_tool.py sign --private ~/geheim/appstore-catalog.pem catalog.json --stamp
./tools/catalog_tool.py verify --pubkey <Base64> catalog.json
```

`--stamp` setzt `timestamp` auf jetzt – **bei jeder Änderung neu stempeln**, sonst lehnen Geräte,
die schon einen neueren Stand kennen, den Katalog als Replay ab. Danach **nicht mehr editieren**
(jedes Byte ist signiert).

Beide Dateien unter der in der App eingetragenen Server-Adresse per HTTPS ablegen:

```
https://server.example/appstore/catalog.json
https://server.example/appstore/catalog.json.sig
```

## 5. Katalog aus den Installationszielen bauen

Statt jede APK einzeln zu signieren (Schritte 3 und 4), holt `sync` die neuesten APKs direkt aus den
Repos, prüft Paketname, Version und Signierer und schreibt den Katalog. Ohne eigene Angaben zeigt
jeder Eintrag auf das **Release-Asset bei GitHub** – es braucht also weder eigenen Speicherplatz noch
zusätzliche Secrets:

```sh
./tools/catalog_tool.py sync --catalog katalog/catalog.json --private ~/geheim/appstore-catalog.pem
```

Voraussetzungen: `gh` (angemeldet – ohne `SUITE_TOKEN` genügt das Token des Repos, solange die Ziele
öffentlich sind), `aapt`/`aapt2` und `apksigner` aus den Android build-tools im `PATH`.

Optionen (jede einzeln, keine ist Pflicht):

- `--private PEM` signiert den Katalog. Ohne den Schlüssel bleibt er unsigniert; das ist ein
  Probelauf, für Geräte unbrauchbar.
- `--appstore-signer HEX` prüft die Suite-Apps gegen das Store-Zertifikat. Fehlt der Wert, prüft
  der Bau nur, dass **alle Suite-Apps denselben Signierer tragen**; den Abgleich mit dem Store
  macht die App beim Installieren. `APPSTORE_SIGNER_SHA256` aus der Umgebung wirkt genauso.
- `--apk-url https://…/apk` kopiert die APKs nach `katalog/apk/` und lässt die Einträge dorthin
  zeigen (eigenes Hosting). Ohne diese Angabe müssen die Ziele `source: "release"` haben, weil nur
  Release-Assets eine öffentliche Adresse haben.
- `--skip-missing` überspringt Ziele ohne abrufbare APK mit einer Warnung, statt abzubrechen.
  Ohne die Option bricht der Lauf ab – lieber kein Katalog als ein Katalog mit stillen Lücken.
- `--only galerie,vigil` baut nur einzelne Ziele (zum Ausprobieren).

Weitere Regeln:

- Quelle je Ziel ist `source` in `tools/installziele.json`: `release` lädt die neueste
  **veröffentlichte** Release-APK (Entwürfe sind nicht abrufbar) samt Release-Text als Changelog,
  `artifact` das `apk-release`-Artefakt des jüngsten erfolgreichen `release.yml` (nur mit
  `--apk-url` sinnvoll).
- Weicht der Signierer einer APK vom erwarteten ab, endet der Lauf mit Fehler. Genau das hält die
  Suite auf einem Schlüssel. Bei Vigil gilt der Pin aus `installziele.json`.
- Ergebnis: `katalog/catalog.json`, mit `--private` zusätzlich `katalog/catalog.json.sig` und mit
  `--apk-url` die APKs unter `katalog/apk/`. Katalog und Signatur gehören unter die in der App
  eingetragene Server-Adresse (`<server>/catalog.json`, `<server>/catalog.json.sig`).

Automatisierung: `.github/workflows/katalog.yml` baut den Katalog täglich und gibt ihn als Artefakt
aus. Der Lauf braucht **keine** Pflichtangaben; alles Optionale wird als Warnung gemeldet:
`SUITE_TOKEN` (lesend auf den Ziel-Repos; sonst das Token des Repos), `APPSTORE_SIGNER_SHA256`
(setzt `tools/suite-release-secrets.sh`), `APPSTORE_CATALOG_PRIVATE_KEY` (PEM des Katalog-Schlüssels)
und `APPSTORE_CATALOG_PUBKEY` (der bereits vorhandene öffentliche Schlüssel des Release-Builds) sowie
die Variable `APPSTORE_APK_URL`. Nach dem Signieren prüft der Workflow den Katalog mit
`catalog_tool.py verify` gegen `APPSTORE_CATALOG_PUBKEY` – also gegen genau den Schlüssel, der in der
App steckt. Das Veröffentlichen auf dem Server bleibt ein bewusster Schritt von Hand.

Tests des Werkzeugs: `python3 -m unittest discover -s tools -p 'test_*.py'`. Sie prüfen unter
anderem, dass `tools/installziele.json`, `InstallTargets.kt` und das `<queries>`-Manifest dieselben
Ziele und denselben Vigil-Pin nennen, und dass ein Lauf ohne Secrets funktioniert.

## 6. Ohne Server: Releases direkt aus den Repos

Bleibt die Server-Adresse in der App leer, fragt der Store die Installationsziele selbst ab:
`GET https://api.github.com/repos/<owner>/<repo>/releases/latest` je Ziel, daraus wird ein
Katalogeintrag (`GitHubReleases.kt`). Angezeigt, geladen und automatisch aktualisiert wird wie beim
Server-Katalog – geprüft wird genauso streng:

- `sha256` und `sizeBytes` stammen aus dem `digest` des Release-Assets; ohne `sha256`-Digest gibt es
  keinen Eintrag.
- `signerSha256` kommt **nicht** aus der Antwort, sondern aus der Policy: erwartet wird das
  Zertifikat des Stores bzw. Vigils Pin. Der Installer prüft danach die echte Signatur der APK.
- Entwürfe und Vorabversionen werden ignoriert, `downloadUrl` muss https sein, es darf genau ein
  `.apk`-Asset geben.
- Den Versionscode liest die App aus den Release-Notizen (`… (versionCode 1) …`). Fehlt er, bleibt
  er unbekannt; dann entscheidet die APK selbst, Downgrade-Schutz und Mindestversion gelten weiter.

Die APKs müssen also nur als Release-Asset veröffentlicht sein – kein eigener Dateiserver nötig.

## 7. Auto-Update in der App

Nach jedem erfolgreichen Abruf (Server-Katalog oder Releases) vergleicht der Store die installierten
Versionen der Installationsziele und installiert neuere nacheinander – je Katalogstand
einmal, abschaltbar unter Einstellungen („Updates automatisch installieren“). Android zeigt dabei
seinen eigenen Bestätigungsdialog, außer der Store ist Geräteverwalter; still installieren darf nur
ein privilegierter Installer. Nur Einträge, die die Signatur-Policy bestehen, werden automatisch
aktualisiert; gesperrte Einträge bleiben mit Begründung sichtbar.
