#!/usr/bin/env bash
set -euo pipefail
# Suite-Release-Secrets: erzeugt (oder nutzt) einen Release-Keystore und setzt die
# Signierungs-Secrets für alle Apps der Suite – außer Vigil (eigene VIGIL_*-Secrets).
# Alle Suite-Apps und der App Store teilen damit ein Zertifikat; genau das verlangt die
# Signatur-Policy des Stores (InstallTargetPolicy, tools/installziele.json). Vigil ist die einzige
# erlaubte Ausnahme. Der Fingerabdruck des Zertifikats wird in jedes Repo als
# APPSTORE_SIGNER_SHA256 gelegt: Damit vergleicht der Release-Workflow jeder App ihre Signatur mit
# dem Store-Schlüssel, und der Katalog-Bau (.github/workflows/katalog.yml) nutzt denselben Wert.
# Aufruf: tools/suite-release-secrets.sh [pfad/zum/release.jks]
# Voraussetzung: gh (angemeldet) und keytool (JDK) im Pfad.

KEYSTORE="${1:-$HOME/.ble1st-release/release.jks}"
ALIAS="ble1st"
ORG="ble1st-labs"
REPOS="Kalender Silberling AppStore Dateimanager Galerie Telefon Betrachter Nachrichten Netzwerkzeug"

command -v gh >/dev/null || { echo "gh fehlt im Pfad." >&2; exit 1; }
command -v keytool >/dev/null || { echo "keytool fehlt im Pfad (JDK nötig)." >&2; exit 1; }

if [ ! -f "$KEYSTORE" ]; then
  echo "Erzeuge neuen Release-Keystore: $KEYSTORE (Alias: $ALIAS)"
  mkdir -p "$(dirname "$KEYSTORE")"
  chmod 700 "$(dirname "$KEYSTORE")"
  read -rsp "Neues Passwort für den Keystore: " pass; echo
  read -rsp "Wiederholen: " pass2; echo
  [ "$pass" = "$pass2" ] || { echo "Passwörter stimmen nicht überein." >&2; exit 1; }
  keytool -genkeypair -v -keystore "$KEYSTORE" -alias "$ALIAS" \
    -keyalg RSA -keysize 4096 -validity 10000 -storetype JKS \
    -storepass "$pass" -keypass "$pass" -dname "CN=Ble1st"
  chmod 600 "$KEYSTORE"
  echo "Keystore erzeugt. Gut sichern (Backup!) – ohne ihn keine Updates mit gleicher Signatur."
else
  echo "Nutze vorhandenen Keystore: $KEYSTORE"
  read -rsp "Passwort des Keystores: " pass; echo
  keytool -list -keystore "$KEYSTORE" -alias "$ALIAS" -storepass "$pass" >/dev/null
fi

FINGERABDRUCK=$(keytool -list -v -keystore "$KEYSTORE" -alias "$ALIAS" -storepass "$pass" \
  | sed -n 's/^[[:space:]]*SHA256: //p' | head -1 | tr -d ':' | tr 'A-F' 'a-f')
[ -n "$FINGERABDRUCK" ] || { echo "Fingerabdruck nicht lesbar." >&2; exit 1; }

TMP_B64="$(mktemp)"
trap 'rm -f "$TMP_B64"' EXIT
chmod 600 "$TMP_B64"
base64 -w0 "$KEYSTORE" > "$TMP_B64"

for repo in $REPOS; do
  echo "== $ORG/$repo"
  gh secret set RELEASE_KEYSTORE_BASE64 --repo "$ORG/$repo" < "$TMP_B64"
  printf '%s' "$pass" | gh secret set RELEASE_STORE_PASSWORD --repo "$ORG/$repo"
  printf '%s' "$pass" | gh secret set RELEASE_KEY_PASSWORD --repo "$ORG/$repo"
  printf '%s' "$ALIAS" | gh secret set RELEASE_KEY_ALIAS --repo "$ORG/$repo"
  printf '%s' "$FINGERABDRUCK" | gh secret set APPSTORE_SIGNER_SHA256 --repo "$ORG/$repo"
done

echo "Fingerabdruck des Release-Zertifikats (SHA-256): $FINGERABDRUCK"
echo "Als APPSTORE_SIGNER_SHA256 in allen Suite-Repos gesetzt."

echo "Fertig. Vigil wurde ausgelassen (nutzt eigene VIGIL_*-Secrets und seinen eigenen Schlüssel)."
echo "Backup-Hinweis: $KEYSTORE gehört in den Passwort-Manager/Backup."
