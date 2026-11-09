"""
shub.py — administração do sHub (convites, aparelhos, registros de campo, deploy, publicação do app).

Credenciais em C:/dev/.env (nunca versionado):
  SHUB_CLOUD_SYNC_URL, SHUB_ADMIN_TOKEN, CloudeFlareAPIToken, CloudeFlareAccountID
Chave de assinatura dos manifestos: C:/dev/.secrets/shub-manifest-signing.pem

  python tools/shub.py invite --note "Fulano" [--days 7] [--uses 1]
  python tools/shub.py devices | revoke <id> | restore <id> | revoke-invite <código>
  python tools/shub.py field [--csv saida.csv]          registros enviados pelos celulares
  python tools/shub.py init-admin                       gera SHUB_ADMIN_TOKEN e envia ao Worker
  python tools/shub.py deploy                           testes + deploy do Worker
  python tools/shub.py publish-app <apk>                manifesto assinado + upload do APK
"""
from __future__ import annotations

import argparse
import csv
import json
import os
import re
import secrets
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "pipeline"))
ENV_FILE = Path(r"C:\dev\.env")
WORKER = REPO / "server" / "worker"
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def env() -> dict[str, str]:
    out = {}
    for line in ENV_FILE.read_text(encoding="utf-8", errors="ignore").splitlines():
        m = re.match(r"^\s*([A-Za-z0-9_-]+)\s*=\s*(.*)$", line)
        if m:
            out[m.group(1)] = m.group(2).strip().strip('"').strip("'")
    return out


def set_env(key: str, value: str) -> None:
    t = ENV_FILE.read_text(encoding="utf-8")
    t = re.sub(rf"^{key}=.*$", f"{key}={value}", t, flags=re.M) if re.search(rf"^{key}=", t, re.M) else t.rstrip("\n") + f"\n{key}={value}\n"
    ENV_FILE.write_text(t, encoding="utf-8")


def wrangler(args: list[str], stdin: str | None = None) -> int:
    e = env()
    proc_env = {**os.environ, "CLOUDFLARE_API_TOKEN": e.get("CloudeFlareAPIToken", ""), "CLOUDFLARE_ACCOUNT_ID": e.get("CloudeFlareAccountID", "")}
    p = subprocess.run(["cmd.exe", "/c", "npx", "wrangler", *args], cwd=WORKER, env=proc_env, input=stdin,
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    print(p.stdout.strip())
    if p.returncode:
        print(p.stderr.strip(), file=sys.stderr)
    return p.returncode


def api(method: str, path: str, body: dict | None = None) -> dict:
    e = env()
    req = urllib.request.Request(e["SHUB_CLOUD_SYNC_URL"].rstrip("/") + path, method=method,
                                 data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Authorization": f"Bearer {e['SHUB_ADMIN_TOKEN']}", "Content-Type": "application/json", "User-Agent": "sHub-admin/2"})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as err:
        sys.exit(f"HTTP {err.code}: {err.read().decode(errors='replace')}")


def publish_app(apk: Path) -> None:
    import zipfile
    from shub_pipeline import manifest
    from shub_pipeline.drive import ROOT_FOLDER_ID, Drive, sha256
    # versionCode/versionName via aapt (build-tools do SDK)
    sdk = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk" / "build-tools"
    aapt = sorted(sdk.glob("*/aapt.exe"))[-1]
    badge = subprocess.run([str(aapt), "dump", "badging", str(apk)], capture_output=True, text=True).stdout
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badge)
    if not m or m.group(1) != "com.saile.shub":
        sys.exit("APK inválido")
    zipfile.ZipFile(apk).testzip()
    body_obj = {"package": m.group(1), "versionCode": int(m.group(2)), "versionName": m.group(3),
                "size": apk.stat().st_size, "sha256": sha256(apk)}
    body, sig = manifest.sign(body_obj, manifest.load_or_create_key())
    out = REPO / ".data" / "app"
    out.mkdir(parents=True, exist_ok=True)
    (out / "app_manifest.json").write_bytes(body)
    (out / "app_manifest.json.sig").write_text(sig)
    d = Drive()
    d.upload(apk, ROOT_FOLDER_ID, "sHub_latest.apk")
    d.upload(out / "app_manifest.json", ROOT_FOLDER_ID)
    d.upload(out / "app_manifest.json.sig", ROOT_FOLDER_ID)
    print(f"Publicado sHub {body_obj['versionName']} (versionCode {body_obj['versionCode']})")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    i = sub.add_parser("invite"); i.add_argument("--note", default=""); i.add_argument("--days", type=int, default=7); i.add_argument("--uses", type=int, default=1)
    sub.add_parser("devices")
    for n in ("revoke", "restore"):
        sub.add_parser(n).add_argument("device_id")
    sub.add_parser("revoke-invite").add_argument("code")
    f = sub.add_parser("field"); f.add_argument("--csv")
    sub.add_parser("init-admin")
    sub.add_parser("deploy")
    sub.add_parser("publish-app").add_argument("apk")
    a = ap.parse_args()

    if a.cmd == "invite":
        r = api("POST", "/admin/invites", {"note": a.note, "days": a.days, "maxUses": a.uses})
        print(f"\n  {r['link']}\n\nVálido por {a.days} dia(s), {a.uses} uso(s). Envie ao eletricista; ele abre no celular com o sHub instalado.")
    elif a.cmd == "devices":
        devs = api("GET", "/admin/devices")["devices"]
        for d in sorted(devs, key=lambda d: d.get("createdAt", 0)):
            print(f"{d['id']}  {'BLOQUEADO' if d.get('revoked') else 'ativo':9}  {d.get('model', ''):12}  {d.get('note', '')}  (app {d.get('appVersion', '?')})")
        print(f"{len(devs)} aparelho(s)")
    elif a.cmd in ("revoke", "restore"):
        print(api("POST", f"/admin/devices/{a.device_id}/{a.cmd}"))
    elif a.cmd == "revoke-invite":
        print(api("POST", f"/admin/invites/{a.code}/revoke"))
    elif a.cmd == "field":
        rows, cursor = [], ""
        while True:
            r = api("GET", "/admin/field" + (f"?cursor={cursor}" if cursor else ""))
            for b in r["batches"]:
                for rec in b["records"]:
                    rows.append({"recebido": b["receivedAt"], "aparelho": b.get("note") or b["device"], **{k: v for k, v in rec.items() if k != "data"},
                                 **{f"dado_{k}": v for k, v in (rec.get("data") or {}).items()}})
            cursor = r.get("cursor")
            if not cursor:
                break
        if a.csv:
            keys = sorted({k for r in rows for k in r})
            with open(a.csv, "w", newline="", encoding="utf-8-sig") as fh:
                w = csv.DictWriter(fh, keys, delimiter=";"); w.writeheader(); w.writerows(rows)
            print(f"{len(rows)} registro(s) → {a.csv}")
        else:
            for r in rows:
                print(r)
    elif a.cmd == "init-admin":
        tok = secrets.token_urlsafe(48)
        set_env("SHUB_ADMIN_TOKEN", tok)
        return wrangler(["secret", "put", "SHUB_ADMIN_TOKEN"], stdin=tok)
    elif a.cmd == "deploy":
        if subprocess.run(["cmd.exe", "/c", "npm", "test"], cwd=WORKER).returncode:
            sys.exit("Testes do Worker falharam; deploy cancelado.")
        return wrangler(["deploy"])
    elif a.cmd == "publish-app":
        publish_app(Path(a.apk))
    return 0


if __name__ == "__main__":
    sys.exit(main())
