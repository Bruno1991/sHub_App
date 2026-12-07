"""
shub.py — administração do sHub (deploy do Worker, publicação do app, conferência do que está publicado).
Desde o Worker v5 não há convites nem ativação de aparelho (fase de testes): quem tem o APK baixa os dados.

Credenciais em C:/dev/.env (nunca versionado):
  SHUB_CLOUD_SYNC_URL, CloudeFlareAPIToken, CloudeFlareAccountID
Chave de assinatura dos manifestos: C:/dev/.secrets/shub-manifest-signing.pem

  python tools/shub.py status                           regiões e versão do app que o Worker está servindo
  python tools/shub.py deploy                           testes + deploy do Worker (wrangler do package-lock)
  python tools/shub.py publish-app <apk>                manifesto assinado + upload do APK (use pipeline/.venv)

Tags de versão (locais; o push só com autorização): publish-app cria app-v<versionName> e deploy cria
worker-deploy-<data> no commit atual. Assim dá para saber de que commit saiu o que está no ar.
"""
from __future__ import annotations

import argparse
import json
import os
import re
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
    if not ENV_FILE.exists():
        return {}
    out = {}
    for line in ENV_FILE.read_text(encoding="utf-8", errors="ignore").splitlines():
        m = re.match(r"^\s*([A-Za-z0-9_-]+)\s*=\s*(.*)$", line)
        if m:
            out[m.group(1)] = m.group(2).strip().strip('"').strip("'")
    return out


def wrangler(args: list[str], stdin: str | None = None) -> int:
    """wrangler da versão fixada no package-lock.json (npm ci se faltar); nunca o que o npx baixar na hora."""
    if not (WORKER / "node_modules" / ".bin" / "wrangler.cmd").exists():
        if subprocess.run(["cmd.exe", "/c", "npm", "ci", "--no-audit", "--no-fund"], cwd=WORKER).returncode:
            sys.exit("npm ci falhou no server/worker")
    e = env()
    proc_env = {**os.environ}
    if e.get("CloudeFlareAPIToken"):
        proc_env["CLOUDFLARE_API_TOKEN"] = e["CloudeFlareAPIToken"]
    if e.get("CloudeFlareAccountID"):
        proc_env["CLOUDFLARE_ACCOUNT_ID"] = e["CloudeFlareAccountID"]
    p = subprocess.run(["cmd.exe", "/c", "npx", "--no-install", "wrangler", *args], cwd=WORKER, env=proc_env, input=stdin,
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    print(p.stdout.strip())
    if p.returncode:
        print(p.stderr.strip(), file=sys.stderr)
    return p.returncode


def git_tag(name: str, message: str) -> None:
    """Tag anotada local no commit atual. Não envia (push só com autorização) e não move tag existente."""
    if subprocess.run(["git", "rev-parse", "-q", "--verify", f"refs/tags/{name}"], cwd=REPO, capture_output=True).returncode == 0:
        print(f"tag {name} já existe; mantida")
        return
    dirty = subprocess.run(["git", "status", "--porcelain", "--untracked-files=no"], cwd=REPO, capture_output=True,
                           text=True).stdout.strip()
    note = " (atenção: havia mudanças não commitadas)" if dirty else ""
    subprocess.run(["git", "tag", "-a", name, "-m", message + note], cwd=REPO, check=True)
    print(f"tag {name} criada{note}")


def get(path: str, allow_404: bool = False) -> dict | None:
    """GET público no Worker (rotas de leitura, sem credencial)."""
    base = env().get("SHUB_CLOUD_SYNC_URL") or os.environ.get("SHUB_CLOUD_SYNC_URL", "")
    if not base:
        sys.exit(f"SHUB_CLOUD_SYNC_URL ausente (defina em {ENV_FILE} ou variável de ambiente)")
    req = urllib.request.Request(base.rstrip("/") + path, headers={"User-Agent": "sHub-admin/3"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as err:
        if allow_404 and err.code == 404:
            return None
        sys.exit(f"HTTP {err.code}: {err.read().decode(errors='replace')}")
    except (urllib.error.URLError, TimeoutError, OSError) as err:
        sys.exit(f"Erro de rede ao acessar {path}: {err}")


def _find_aapt() -> Path:
    sdk_root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk")
    sdk = Path(sdk_root) / "build-tools"
    candidates = list(sdk.glob("*/aapt.exe"))
    if not candidates:
        sys.exit(f"aapt.exe não encontrado em {sdk}; instale o Android SDK build-tools")
    return max(candidates, key=lambda p: tuple(int(x) for x in re.findall(r"\d+", p.parent.name)))


def publish_app(apk: Path, canal: str = "prod") -> None:
    import zipfile
    from shub_pipeline import manifest
    from shub_pipeline.common import DATA_ROOT
    from shub_pipeline import publish
    from shub_pipeline.drive import Drive, sha256
    if not apk.exists():
        sys.exit(f"APK não encontrado: {apk}")
    # versionCode/versionName via aapt (build-tools do SDK)
    aapt = _find_aapt()
    try:
        badge = subprocess.run([str(aapt), "dump", "badging", str(apk)], capture_output=True, text=True, check=True).stdout
    except subprocess.CalledProcessError as err:
        sys.exit(f"aapt falhou ao ler {apk}: {(err.stderr or err.stdout or '').strip()}")
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badge)
    if not m or m.group(1) != "com.saile.shub":
        sys.exit("APK inválido")
    with zipfile.ZipFile(apk) as zf:
        bad = zf.testzip()   # devolve o 1º arquivo com CRC ruim (não lança exceção)
    if bad:
        sys.exit(f"APK corrompido ({bad})")
    body_obj = {"package": m.group(1), "versionCode": int(m.group(2)), "versionName": m.group(3),
                "size": apk.stat().st_size, "sha256": sha256(apk)}
    body, sig = manifest.sign(body_obj, manifest.load_signing_key())
    out = DATA_ROOT / "app"
    out.mkdir(parents=True, exist_ok=True)
    (out / "app_manifest.json").write_bytes(body)
    (out / "app_manifest.json.sig").write_text(sig)
    d = Drive()
    root = publish.channel_root(d, canal)  # teste: energisa-data/teste/ (docs/UPDATES.md §3)
    # o APK fica no mesmo ID de propósito: o link do sHub_latest.apk é o que se compartilha para instalar
    d.upload(apk, root, "sHub_latest.apk")
    d.upload(out / "app_manifest.json", root)
    d.upload(out / "app_manifest.json.sig", root)
    print(f"Publicado sHub {body_obj['versionName']} (versionCode {body_obj['versionCode']}) no canal {canal}")
    if canal == "prod":
        git_tag(f"app-v{body_obj['versionName']}", f"sHub {body_obj['versionName']} publicado (sha256 {body_obj['sha256'][:12]})")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("status")
    sub.add_parser("deploy")
    pa = sub.add_parser("publish-app")
    pa.add_argument("apk")
    pa.add_argument("--canal", choices=["prod", "teste"], default="prod")
    a = ap.parse_args()

    if a.cmd == "status":
        import base64
        for r in get("/regions?force=1")["regions"]:
            print(f"{r['uf']}  {r['name']}  versão {r['version']}  {r['size'] / 2**20:,.1f} MB")
        app_resp = get("/app", allow_404=True)
        if app_resp is None:
            print("App: não publicado (HTTP 404)")
        else:
            app = json.loads(base64.b64decode(app_resp["manifest"]))
            print(f"App {app['versionName']} (versionCode {app['versionCode']})")
    elif a.cmd == "deploy":
        if subprocess.run(["cmd.exe", "/c", "npm", "test"], cwd=WORKER).returncode:
            sys.exit("Testes do Worker falharam; deploy cancelado.")
        rc = wrangler(["deploy"])
        if rc == 0:
            from datetime import datetime
            version = json.loads((WORKER / "package.json").read_text(encoding="utf-8"))["version"]
            git_tag(f"worker-deploy-{datetime.now():%Y.%m.%d.%H%M}", f"Worker {version} publicado")
        return rc
    elif a.cmd == "publish-app":
        publish_app(Path(a.apk), a.canal)
    return 0


if __name__ == "__main__":
    sys.exit(main())
