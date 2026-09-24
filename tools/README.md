# Katalog signieren

Der App Store zeigt nur einen Katalog an, dessen **Ed25519-Signatur** zum fest eingebauten
öffentlichen Schlüssel passt und dessen `timestamp` nicht älter ist als der zuletzt angenommene
(Replay-Schutz). Format und Prüfregeln: `app/src/main/java/de/ble1st/appstore/data/CatalogVerification.kt`.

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
