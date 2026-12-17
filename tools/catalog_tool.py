#!/usr/bin/env python3
"""Schlüssel erzeugen, catalog.json prüfen und signieren – Gegenstück zu CatalogVerification.kt.

Befehle:
  keygen  --out-private PFAD            Ed25519-Schlüsselpaar erzeugen; privater Schlüssel (PEM,
                                        Dateirechte 0600) nach PFAD, öffentlicher als Base64 auf stdout.
  pubkey  --private PFAD                Öffentlichen Schlüssel (Base64) aus dem privaten ausgeben.
  sign    --private PFAD KATALOG        KATALOG prüfen und KATALOG.sig (Base64-Signatur) schreiben.
          [--stamp]                     vorher "timestamp" auf die aktuelle Zeit setzen.
  verify  --pubkey BASE64 KATALOG       Signatur und Format wie die App prüfen.
  entry   APK --id ID --url URL         Katalogeintrag (JSON) für eine APK ausgeben: SHA-256,
          [--name NAME]                 Größe und – falls apksigner verfügbar – Paketname, Version
                                        und Signierer-Fingerabdruck.

Den privaten Schlüssel NIE ins Projektverzeichnis oder ein Repository legen.
Benötigt: pip install cryptography
"""
import argparse
import base64
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey, Ed25519PublicKey

FORMAT_VERSION = 1
MAX_CATALOG_BYTES = 2 * 1024 * 1024
HEX64 = re.compile(r"^[0-9a-fA-F]{64}$")
PACKAGE = re.compile(r"^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$")
ID = re.compile(r"^[A-Za-z0-9._-]{1,100}$")
REQUIRED = ["id", "displayName", "packageName", "versionName", "versionCode", "sizeBytes",
            "sha256", "signerSha256", "downloadUrl"]


def die(msg):
    print(f"Fehler: {msg}", file=sys.stderr)
    sys.exit(1)


def load_private(path):
    with open(path, "rb") as f:
        key = serialization.load_pem_private_key(f.read(), password=None)
    if not isinstance(key, Ed25519PrivateKey):
        die("kein Ed25519-Schlüssel")
    return key


def public_b64(private_key):
    raw = private_key.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)
    return base64.b64encode(raw).decode()


def is_int(v):
    return isinstance(v, int) and not isinstance(v, bool)


def validate(data):
    """Dieselben Regeln wie CatalogVerification.parse – lieber hier scheitern als in der App."""
    if not isinstance(data, dict):
        die("Katalog muss ein JSON-Objekt sein")
    if data.get("formatVersion") != FORMAT_VERSION:
        die(f"formatVersion muss {FORMAT_VERSION} sein")
    if not is_int(data.get("timestamp")) or data["timestamp"] <= 0:
        die("timestamp muss eine positive Ganzzahl (Unix-Sekunden) sein")
    apps = data.get("apps")
    if not isinstance(apps, list):
        die('"apps" fehlt oder ist keine Liste')
    ids, packages = set(), set()
    for i, app in enumerate(apps):
        where = f"Eintrag {i}"
        if not isinstance(app, dict):
            die(f"{where} ist kein Objekt")
        for key in REQUIRED:
            if key not in app:
                die(f'{where}: Pflichtfeld "{key}" fehlt')
        for key in ["id", "displayName", "packageName", "versionName", "sha256", "signerSha256", "downloadUrl"]:
            if not isinstance(app[key], str) or not app[key].strip():
                die(f'{where}: "{key}" muss ein nicht leerer Text sein')
        for key in ["versionCode", "sizeBytes"]:
            if not is_int(app[key]) or app[key] <= 0:
                die(f'{where}: "{key}" muss eine positive Ganzzahl sein')
        min_vc = app.get("minVersionCode", 0)
        if not is_int(min_vc) or not 0 <= min_vc <= app["versionCode"]:
            die(f"{where}: minVersionCode muss zwischen 0 und versionCode liegen")
        if not ID.match(app["id"]):
            die(f'{where}: ungültige id "{app["id"]}"')
        if not PACKAGE.match(app["packageName"]):
            die(f'{where}: ungültiger packageName "{app["packageName"]}"')
        for key in ["sha256", "signerSha256"]:
            if not HEX64.match(app[key]):
                die(f'{where}: "{key}" muss 64 Hex-Zeichen haben')
        if not app["downloadUrl"].lower().startswith("https://"):
            die(f"{where}: downloadUrl muss https:// verwenden")
        if app["sizeBytes"] > 512 * 1024 * 1024:
            die(f"{where}: sizeBytes über 512 MiB")
        if "changelog" in app and not isinstance(app["changelog"], str):
            die(f"{where}: changelog muss Text sein")
        if app["id"] in ids or app["packageName"] in packages:
            die(f"{where}: doppelte id oder packageName")
        ids.add(app["id"])
        packages.add(app["packageName"])


def cmd_keygen(args):
    if os.path.exists(args.out_private):
        die(f"{args.out_private} existiert bereits – nicht überschrieben")
    # Ed25519 ist der Katalog-Signaturalgorithmus der App (android-kotlin-seitig ebenfalls Ed25519).
    # Gegen klassische Angreifer ausreichend; ein Umstieg auf PQC braucht erst Unterstuetzung im
    # Android-Keystore/Conscrypt. Bewusst belassen.
    # nosemgrep: codacy.python.security.quantum-vulnerable-crypto
    key = Ed25519PrivateKey.generate()
    pem = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    fd = os.open(args.out_private, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(pem)
    print(public_b64(key))
    print(f"Privater Schlüssel: {args.out_private} (sicher aufbewahren, nicht ins Repo!)", file=sys.stderr)


def cmd_pubkey(args):
    print(public_b64(load_private(args.private)))


def cmd_sign(args):
    with open(args.catalog, "rb") as f:
        raw = f.read()
    data = json.loads(raw.decode("utf-8"))
    if args.stamp:
        data["timestamp"] = int(time.time())
    validate(data)
    if data["timestamp"] > time.time() + 300:
        die("timestamp liegt in der Zukunft – das würde spätere Kataloge bis dahin blockieren")
    if args.stamp:
        raw = (json.dumps(data, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        with open(args.catalog, "wb") as f:
            f.write(raw)
    if len(raw) > MAX_CATALOG_BYTES:
        die("Katalog größer als 2 MiB")
    # Siehe cmd_keygen: Ed25519 ist hier die etablierte, plattformseitig unterstuetzte Wahl.
    # nosemgrep: codacy.python.security.quantum-vulnerable-crypto
    signature = load_private(args.private).sign(raw)
    with open(args.catalog + ".sig", "w") as f:
        f.write(base64.b64encode(signature).decode() + "\n")
    print(f"Signiert: {args.catalog}.sig (timestamp {data['timestamp']}, {len(data['apps'])} Apps)")


def cmd_verify(args):
    with open(args.catalog, "rb") as f:
        raw = f.read()
    with open(args.catalog + ".sig") as f:
        signature = base64.b64decode("".join(f.read().split()), validate=True)
    key = Ed25519PublicKey.from_public_bytes(base64.b64decode(args.pubkey))
    try:
        key.verify(signature, raw)
    except InvalidSignature:
        die("Signatur ungültig")
    validate(json.loads(raw.decode("utf-8")))
    print("OK: Signatur und Format gültig")


def cmd_entry(args):
    with open(args.apk, "rb") as f:
        content = f.read()
    entry = {
        "id": args.id,
        "displayName": args.name or args.id,
        "packageName": "",
        "versionName": "",
        "versionCode": 0,
        "minVersionCode": 0,
        "sizeBytes": len(content),
        "sha256": hashlib.sha256(content).hexdigest(),
        "signerSha256": "",
        "downloadUrl": args.url,
        "changelog": "",
    }
    aapt = shutil.which("aapt2") or shutil.which("aapt")
    if aapt:
        # aapt stammt aus shutil.which (absoluter Pfad), Liste statt Shell-String, kein shell=True.
        # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
        out = subprocess.run([aapt, "dump", "badging", args.apk], capture_output=True, text=True).stdout
        m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out)
        if m:
            entry["packageName"], entry["versionCode"], entry["versionName"] = m.group(1), int(m.group(2)), m.group(3)
    apksigner = shutil.which("apksigner")
    if apksigner:
        # Wie oben: absoluter Pfad, Argumentliste, kein shell=True.
        # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
        out = subprocess.run([apksigner, "verify", "--print-certs", args.apk], capture_output=True, text=True).stdout
        m = re.search(r"certificate SHA-256 digest: ([0-9a-f]{64})", out)
        if m:
            entry["signerSha256"] = m.group(1)
    missing = [k for k in ["packageName", "versionName", "signerSha256"] if not entry[k]]
    if missing:
        print(f"Hinweis: bitte von Hand ergänzen: {', '.join(missing)} (aapt2/apksigner nicht im PATH)", file=sys.stderr)
    print(json.dumps(entry, ensure_ascii=False, indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("keygen"); p.add_argument("--out-private", required=True); p.set_defaults(fn=cmd_keygen)
    p = sub.add_parser("pubkey"); p.add_argument("--private", required=True); p.set_defaults(fn=cmd_pubkey)
    p = sub.add_parser("sign"); p.add_argument("--private", required=True); p.add_argument("catalog")
    p.add_argument("--stamp", action="store_true"); p.set_defaults(fn=cmd_sign)
    p = sub.add_parser("verify"); p.add_argument("--pubkey", required=True); p.add_argument("catalog"); p.set_defaults(fn=cmd_verify)
    p = sub.add_parser("entry"); p.add_argument("apk"); p.add_argument("--id", required=True)
    p.add_argument("--url", required=True); p.add_argument("--name"); p.set_defaults(fn=cmd_entry)
    args = parser.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
