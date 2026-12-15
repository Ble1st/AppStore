#!/usr/bin/env bash
set -euo pipefail
# Suite-Release-Secrets: erzeugt (oder nutzt) einen Release-Keystore und setzt die
# Signierungs-Secrets für alle Apps der Suite – außer Vigil (eigene VIGIL_*-Secrets).
# Aufruf: tools/suite-release-secrets.sh [pfad/zum/release.jks]
# Voraussetzung: gh (angemeldet) und keytool (JDK) im Pfad.

KEYSTORE="${1:-$HOME/.ble1st-release/release.jks}"
ALIAS="ble1st"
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

TMP_B64="$(mktemp)"
trap 'rm -f "$TMP_B64"' EXIT
chmod 600 "$TMP_B64"
base64 -w0 "$KEYSTORE" > "$TMP_B64"

for repo in $REPOS; do
  echo "== Ble1st/$repo"
  gh secret set RELEASE_KEYSTORE_BASE64 --repo "Ble1st/$repo" < "$TMP_B64"
  printf '%s' "$pass" | gh secret set RELEASE_STORE_PASSWORD --repo "Ble1st/$repo"
  printf '%s' "$pass" | gh secret set RELEASE_KEY_PASSWORD --repo "Ble1st/$repo"
  printf '%s' "$ALIAS" | gh secret set RELEASE_KEY_ALIAS --repo "Ble1st/$repo"
done

echo "Fertig. Vigil wurde ausgelassen (nutzt eigene VIGIL_*-Secrets)."
echo "Backup-Hinweis: $KEYSTORE gehört in den Passwort-Manager/Backup."
