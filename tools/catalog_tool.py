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
  sync    --catalog PFAD                Katalog aus den Installationszielen bauen (tools/
          [--apk-url URL]               installziele.json): je Ziel die neueste APK aus Release
          [--targets DATEI]             oder Workflow-Artefakt des Repos holen, Signierer gegen die
          [--private PEM]               Policy prüfen und den Katalog schreiben. Ohne --apk-url
          [--appstore-signer HEX]       zeigen die Einträge direkt auf die Release-Assets bei
          [--workdir DIR] [--only IDS]  GitHub; mit --apk-url werden die APKs nach PFAD/apk/
          [--skip-missing]              kopiert. Ohne --private bleibt der Katalog unsigniert.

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
import tempfile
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
REPOSITORY = re.compile(r"^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
TARGET_FIELDS = ["id", "displayName", "packageName", "repository", "signer", "source"]
TARGETS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "installziele.json")
DEFAULT_WORKFLOW = "release.yml"
DEFAULT_ARTIFACT = "apk-release"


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
    write_signature(args.catalog, args.private)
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



def write_signature(catalog_path, private_path):
    """Schreibt catalog_path + ".sig" (Base64-Ed25519) über die exakten Bytes der Datei."""
    with open(catalog_path, "rb") as f:
        raw = f.read()
    if len(raw) > MAX_CATALOG_BYTES:
        die("Katalog größer als 2 MiB")
    # Siehe cmd_keygen: Ed25519 ist hier die etablierte, plattformseitig unterstuetzte Wahl.
    # nosemgrep: codacy.python.security.quantum-vulnerable-crypto
    signature = load_private(private_path).sign(raw)
    with open(catalog_path + ".sig", "w") as f:
        f.write(base64.b64encode(signature).decode() + "\n")


def normalize_hex(value):
    """64 Hex-Zeichen mit oder ohne Doppelpunkte, jede Schreibweise – sonst None."""
    if not isinstance(value, str):
        return None
    cleaned = value.strip().replace(":", "").lower()
    return cleaned if HEX64.match(cleaned) else None


def _read_targets_file(path):
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
    except OSError as e:
        die(f"Zieldatei nicht lesbar: {e}")
    except json.JSONDecodeError as e:
        die(f"Zieldatei ist kein JSON: {e}")
    if not isinstance(data, dict) or data.get("formatVersion") != 1:
        die("Zieldatei: formatVersion muss 1 sein")
    targets = data.get("targets")
    if not isinstance(targets, list) or not targets:
        die('Zieldatei: "targets" fehlt oder ist leer')
    return targets


def _check_target(target, where, ids, packages):
    """Ein Ziel gegen Format und Signatur-Policy prüfen (Vigil-Pin oder "appstore")."""
    if not isinstance(target, dict):
        die(f"{where} ist kein Objekt")
    for key in TARGET_FIELDS:
        if not isinstance(target.get(key), str) or not target[key].strip():
            die(f'{where}: Pflichtfeld "{key}" fehlt')
    if not ID.match(target["id"]):
        die(f'{where}: ungültige id "{target["id"]}"')
    if not PACKAGE.match(target["packageName"]):
        die(f'{where}: ungültiger packageName "{target["packageName"]}"')
    if not REPOSITORY.match(target["repository"]):
        die(f'{where}: repository muss "owner/name" sein')
    if target["signer"] != "appstore" and not normalize_hex(target["signer"]):
        die(f'{where}: signer ist weder "appstore" noch ein SHA-256-Fingerabdruck')
    if target["source"] not in ("release", "artifact"):
        die(f'{where}: source muss "release" oder "artifact" sein')
    if target["id"] in ids or target["packageName"] in packages:
        die(f"{where}: doppelte id oder packageName")
    ids.add(target["id"])
    packages.add(target["packageName"])


def load_targets(path=None):
    """Liest und prüft tools/installziele.json (dieselben Ziele wie InstallTargets.kt)."""
    targets = _read_targets_file(path or TARGETS_FILE)
    ids, packages = set(), set()
    for index, target in enumerate(targets):
        _check_target(target, f"Ziel {index}", ids, packages)
    return targets


def expected_signer(target, appstore_signer):
    """Erwarteter Signierer: Store-Zertifikat, `None` (unbekannt) oder der Pin des Ziels.

    Ohne Store-Fingerabdruck bleibt `None`: Der Lauf prüft dann nur, dass alle Suite-Ziele
    untereinander denselben Signierer tragen (`check_suite_signer`). Die Gleichheit mit dem
    App-Store-Zertifikat erzwingt die App selbst beim Installieren.
    """
    if target["signer"] == "appstore":
        return normalize_hex(appstore_signer)
    return normalize_hex(target["signer"])


def check_suite_signer(gebaut, appstore_signer):
    """Alle Suite-Ziele müssen denselben Signierer tragen – und mit Fingerabdruck genau diesen."""
    signierer = {entry["signerSha256"] for target, entry in gebaut if target["signer"] == "appstore"}
    if not signierer:
        return
    if len(signierer) > 1:
        die("Suite-Apps sind unterschiedlich signiert (" + ", ".join(sorted(signierer)) +
            ") – der Store würde sie beim Installieren ablehnen")
    erwartet = normalize_hex(appstore_signer)
    if erwartet is None:
        print(f"Hinweis: APPSTORE_SIGNER_SHA256 fehlt – Suite-Signierer nur untereinander "
              f"verglichen ({signierer.pop()}); den Abgleich mit dem Store macht die App beim "
              f"Installieren.", file=sys.stderr)
        return
    if erwartet not in signierer:
        die(f"Suite-Signierer {signierer.pop()} weicht vom App Store ({erwartet}) ab")


def gh(*args):
    """Ruft die GitHub CLI auf (angemeldet); Fehler enden mit ihrer Meldung."""
    exe = shutil.which("gh")
    if not exe:
        die("gh fehlt im PATH (GitHub CLI, angemeldet via `gh auth login`)")
    # Absoluter Pfad aus shutil.which, Argumentliste, kein shell=True.
    # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
    result = subprocess.run([exe, *args], capture_output=True, text=True)  # nosec B603
    if result.returncode != 0:
        die(f"gh {' '.join(args)} fehlgeschlagen: {result.stderr.strip() or result.stdout.strip()}")
    return result.stdout


def apk_metadata(apk_path):
    """Pflichtangaben einer APK: Paketname, Version und Signierer-Fingerabdruck."""
    aapt = shutil.which("aapt2") or shutil.which("aapt")
    apksigner = shutil.which("apksigner")
    if not aapt or not apksigner:
        die("aapt2 und apksigner müssen im PATH liegen (Android SDK build-tools)")
    # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
    badging = subprocess.run([aapt, "dump", "badging", apk_path], capture_output=True, text=True).stdout  # nosec B603
    match = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", badging)
    if not match:
        die(f"{apk_path}: Paketdaten nicht lesbar")
    # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
    certs = subprocess.run([apksigner, "verify", "--print-certs", apk_path], capture_output=True, text=True).stdout  # nosec B603
    signer = re.search(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", certs)
    if not signer:
        die(f"{apk_path}: Signaturzertifikat nicht lesbar (unsigniert?)")
    return {
        "packageName": match.group(1),
        "versionCode": int(match.group(2)),
        "versionName": match.group(3),
        "signerSha256": normalize_hex(signer.group(1)),
    }


def pick_apk(directory):
    """Genau eine APK im Verzeichnis – bei mehreren wäre die Auswahl geraten."""
    found = sorted(
        os.path.join(root, name)
        for root, _, files in os.walk(directory)
        for name in files
        if name.lower().endswith(".apk")
    )
    if not found:
        return None
    if len(found) > 1:
        die(f"mehrere APKs in {directory}: {', '.join(os.path.basename(f) for f in found)}")
    return found[0]


def fetch_release_apk(target, dest):
    """Neueste veröffentlichte Release-APK samt Release-Text und öffentlicher Download-URL."""
    repo = target["repository"]
    releases = json.loads(gh("release", "list", "--repo", repo, "--limit", "20",
                             "--json", "tagName,isDraft") or "[]")
    published = [release for release in releases if not release.get("isDraft")]
    if not published:
        return None, "", None
    tag = published[0]["tagName"]
    os.makedirs(dest, exist_ok=True)
    gh("release", "download", tag, "--repo", repo, "--pattern", "*.apk", "--dir", dest, "--clobber")
    apk = pick_apk(dest)
    if not apk:
        return None, "", None
    # Ohne eigenes Hosting zeigt der Katalogeintrag auf genau dieses Release-Asset.
    url = f"https://github.com/{repo}/releases/download/{tag}/{os.path.basename(apk)}"
    try:
        notes = json.loads(gh("release", "view", tag, "--repo", repo, "--json", "body")).get("body") or ""
    except SystemExit:
        notes = ""
    return apk, notes, url


def fetch_artifact_apk(target, dest):
    """APK aus dem jüngsten erfolgreichen Lauf des Release-Workflows."""
    repo = target["repository"]
    runs = json.loads(gh("run", "list", "--repo", repo,
                         "--workflow", target.get("workflow") or DEFAULT_WORKFLOW,
                         "--limit", "10", "--json", "databaseId,conclusion") or "[]")
    successful = [run for run in runs if run.get("conclusion") == "success"]
    if not successful:
        return None, "", None
    os.makedirs(dest, exist_ok=True)
    gh("run", "download", str(successful[0]["databaseId"]), "--repo", repo,
       "--name", target.get("artifact") or DEFAULT_ARTIFACT, "--dir", dest)
    # Artefakte haben keine öffentliche URL – hier hilft nur --apk-url mit eigenem Hosting.
    return pick_apk(dest), "", None


def build_entry(target, apk_path, apk_url, appstore_signer, metadata=None, changelog="",
                download_url=None):
    """Katalogeintrag eines Ziels – fremder Signierer bricht ab, wenn er bekannt ist."""
    info = metadata or apk_metadata(apk_path)
    if info["packageName"] != target["packageName"]:
        die(f'{target["repository"]}: APK ist {info["packageName"]}, erwartet {target["packageName"]}')
    if info["versionCode"] <= 0:
        die(f'{target["repository"]}: versionCode fehlt in der APK')
    expected = expected_signer(target, appstore_signer)
    if expected is not None and info["signerSha256"] != expected:
        die(f'{target["repository"]}: Signierer {info["signerSha256"]} weicht von {expected} ab – '
            "die App würde als fremde Signatur abgelehnt (Suite = App-Store-Schlüssel, Vigil = Release-Pin)")
    with open(apk_path, "rb") as f:
        content = f.read()
    file_name = f'{target["id"]}-{info["versionCode"]}.apk'
    if apk_url:
        url = f"{apk_url.rstrip('/')}/{file_name}"
    elif download_url:
        url = download_url
    else:
        die(f'{target["repository"]}: ohne --apk-url braucht dieses Ziel eine veröffentlichte '
            "Release-APK (Workflow-Artefakte haben keine öffentliche Adresse)")
    entry = {
        "id": target["id"],
        "displayName": target["displayName"],
        "packageName": target["packageName"],
        "versionName": info["versionName"],
        "versionCode": info["versionCode"],
        "minVersionCode": int(target.get("minVersionCode", 0)),
        "sizeBytes": len(content),
        "sha256": hashlib.sha256(content).hexdigest(),
        "signerSha256": info["signerSha256"],
        "downloadUrl": url,
        "changelog": (changelog or "")[:20000],
    }
    return entry, (file_name if apk_url else None)


def cmd_sync(args):
    targets = load_targets(args.targets)
    appstore_signer = args.appstore_signer or os.environ.get("APPSTORE_SIGNER_SHA256", "")
    if args.only:
        wanted = {part.strip() for part in args.only.split(",") if part.strip()}
        unknown = wanted - {target["id"] for target in targets}
        if unknown:
            die(f"unbekannte Ziele: {', '.join(sorted(unknown))}")
        targets = [target for target in targets if target["id"] in wanted]
    if args.apk_url and not args.apk_url.lower().startswith("https://"):
        die("--apk-url muss https:// verwenden (die App lädt nur von dort)")

    catalog_path = os.path.abspath(args.catalog)
    out_dir = os.path.dirname(catalog_path)
    apk_dir = os.path.join(out_dir, "apk")
    os.makedirs(apk_dir if args.apk_url else out_dir, exist_ok=True)
    work_dir = args.workdir or tempfile.mkdtemp(prefix="katalog-")

    gebaut = []
    for target in targets:
        dest = os.path.join(work_dir, target["id"])
        if target["source"] == "release":
            apk, notes, download_url = fetch_release_apk(target, dest)
        else:
            apk, notes, download_url = fetch_artifact_apk(target, dest)
        if not apk:
            meldung = (f'{target["repository"]}: keine veröffentlichte Release-APK und kein '
                       f'"{target.get("workflow") or DEFAULT_WORKFLOW}"-Artefakt gefunden')
            if not args.skip_missing:
                die(meldung + " (mit --skip-missing überspringen)")
            print(f"::warning::{target['id']} übersprungen: {meldung}", file=sys.stderr)
            continue
        entry, file_name = build_entry(target, apk, args.apk_url, appstore_signer,
                                       changelog=notes, download_url=download_url)
        if file_name:
            shutil.copyfile(apk, os.path.join(apk_dir, file_name))
        gebaut.append((target, entry))
        print(f'{target["id"]}: {entry["versionName"]} (versionCode {entry["versionCode"]}) '
              f'-> {entry["downloadUrl"]}', file=sys.stderr)

    check_suite_signer(gebaut, appstore_signer)
    entries = [entry for _, entry in gebaut]
    catalog = {"formatVersion": FORMAT_VERSION, "timestamp": int(time.time()), "apps": entries}
    validate(catalog)
    with open(catalog_path, "wb") as f:
        f.write((json.dumps(catalog, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))
    ziel = f", APKs in {apk_dir}" if args.apk_url else ""
    print(f"Katalog geschrieben: {catalog_path} ({len(entries)} Apps{ziel})")
    if not entries:
        print("Hinweis: kein Ziel hatte eine abrufbare APK – der Katalog ist leer.", file=sys.stderr)
    if args.private:
        write_signature(catalog_path, args.private)
        print(f"Signiert: {catalog_path}.sig")
    else:
        print("Hinweis: ohne --private bleibt der Katalog unsigniert (Probelauf, für Geräte "
              "unbrauchbar).", file=sys.stderr)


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
    p = sub.add_parser("sync"); p.add_argument("--catalog", required=True)
    p.add_argument("--apk-url"); p.add_argument("--private")
    p.add_argument("--appstore-signer"); p.add_argument("--targets", default=TARGETS_FILE)
    p.add_argument("--workdir"); p.add_argument("--only")
    p.add_argument("--skip-missing", action="store_true"); p.set_defaults(fn=cmd_sync)
    args = parser.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
