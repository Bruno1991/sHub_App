"""Manifesto do pacote de região, assinado com ECDSA P-256 (SHA-256).

manifest_<uf>.json      conteúdo canônico (UTF-8, chaves ordenadas)
manifest_<uf>.json.sig  assinatura DER em Base64 dos bytes exatos do manifesto

O app embute a chave pública e recusa qualquer pacote cujo manifesto não confira, ou cujo arquivo
não tenha o SHA-256 declarado. Assim nem o Worker nem o Drive precisam ser confiáveis para integridade.
A chave privada fica FORA do repositório (C:/dev/.secrets/shub-manifest-signing.pem).
"""
from __future__ import annotations

import base64
import hashlib
import json
from datetime import datetime, timezone
from pathlib import Path

from ecdsa import NIST256p, SigningKey, VerifyingKey
from ecdsa.util import sigdecode_der, sigencode_der

from .drive import sha256

DEFAULT_KEY = Path(r"C:\dev\.secrets\shub-manifest-signing.pem")
APP_PUBLIC_KEY = Path(__file__).resolve().parents[2] / "config" / "manifest_public_key.txt"


class SigningKeyError(RuntimeError):
    pass


def app_public_keys(public: Path = APP_PUBLIC_KEY) -> list[str]:
    """Chaves públicas que o app aceita (uma por linha; "#" comenta). Mais de uma = troca de chave em andamento."""
    return [ln.strip() for ln in public.read_text(encoding="utf-8-sig").splitlines()
            if ln.strip() and not ln.strip().startswith("#")]


def load_signing_key(path: Path = DEFAULT_KEY, public: Path = APP_PUBLIC_KEY) -> SigningKey:
    """Chave de PUBLICAÇÃO: precisa existir e ser o par de uma das chaves públicas embutidas no app.

    Nunca cria chave nova: um manifesto assinado com outra chave seria recusado por todos os apps, inclusive a
    atualização do app (sem conserto pela própria atualização). Troca de chave: docs/RUNBOOKS.md.
    """
    if not path.exists():
        raise SigningKeyError(f"chave de assinatura ausente: {path} (restaure o backup; NÃO gere outra)")
    sk = SigningKey.from_pem(path.read_text())
    if public_key_b64(sk) not in app_public_keys(public):
        raise SigningKeyError(f"{path} não corresponde a nenhuma chave pública do app ({public}); publicação abortada")
    return sk


def load_or_create_key(path: Path = DEFAULT_KEY) -> SigningKey:
    """Só para testes e para a criação inicial do projeto. Para publicar, use load_signing_key()."""
    if path.exists():
        return SigningKey.from_pem(path.read_text())
    path.parent.mkdir(parents=True, exist_ok=True)
    sk = SigningKey.generate(curve=NIST256p)
    path.write_text(sk.to_pem().decode())
    return sk


def public_key_b64(sk: SigningKey) -> str:
    """Chave pública SPKI (DER) em Base64 — é o que vai no app."""
    return base64.b64encode(sk.get_verifying_key().to_der()).decode()


GZIP_SUFFIXES = (".sqlite",)  # PMTiles já vêm comprimidos por tile: gzip não ganha nada (medido 12/11/2026)


def gzip_transport(p: Path) -> Path:
    """<arquivo>.gz ao lado do arquivo, determinístico (sem nome nem data no cabeçalho): mesma entrada, mesmos bytes.

    Refeito quando o conteúdo do arquivo muda: o SHA-256 do cru fica em <arquivo>.gz.src (a data de modificação não
    serve: uma cópia que preserva a data deixaria o .gz velho no manifesto). Ver docs/UPDATES.md §1.
    """
    import gzip
    import shutil

    gz = p.with_name(p.name + ".gz")
    marker = p.with_name(p.name + ".gz.src")
    raw_sha = sha256(p)
    if gz.exists() and marker.exists() and marker.read_text().strip() == raw_sha:
        return gz
    part = gz.with_name(gz.name + ".partial")
    with open(p, "rb") as src, open(part, "wb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw,
                                                                         compresslevel=6, mtime=0) as out:
        shutil.copyfileobj(src, out, 8 << 20)
    part.replace(gz)
    marker.write_text(raw_sha)
    return gz


def _entry(kind: str, p: Path) -> dict:
    e = {"kind": kind, "name": p.name, "size": p.stat().st_size, "sha256": sha256(p)}
    if p.suffix in GZIP_SUFFIXES:
        gz = gzip_transport(p)
        e["transport"] = {"encoding": "gzip", "name": gz.name, "size": gz.stat().st_size, "sha256": sha256(gz)}
    return e


def transport_paths(m: dict, folder: Path) -> list[Path]:
    """Arquivos comprimidos declarados no manifesto (sobem para o Drive junto com os crus)."""
    return [folder / f["transport"]["name"] for f in m["files"] if "transport" in f]


def next_version(previous: str | None = None, now: datetime | None = None) -> str:
    """aaaa.mm.dd.hhmm, sempre maior que [previous]: o app compara o texto (ordem de texto = ordem de data) e só
    aceita versão maior. Gerado de novo no mesmo minuto, ganha os segundos; no mesmo segundo, um dígito a mais."""
    now = now or datetime.now(timezone.utc)
    for v in (now.strftime("%Y.%m.%d.%H%M"), now.strftime("%Y.%m.%d.%H%M%S")):
        if previous is None or v > previous:
            return v
    return previous + "1"


def previous_version(path: Path) -> str | None:
    """Versão do manifesto já gerado em [path]; None se não houver ou não der para ler."""
    try:
        return str(json.loads(path.read_bytes())["version"])
    except (OSError, ValueError, KeyError, TypeError):
        return None


def build(region: dict, files: list[tuple[str, Path]], version: str | None = None) -> dict:
    """[files] = [(kind, caminho)].

    kinds: network, clients, municipalities, basemap (padrao_<uf>.pmtiles, vetorial), satellite_uf
    (satelite_<uf>.pmtiles, camada satélite opcional da UF, 2.7.0; até o 2.6 "satellite") e satellite_detail
    (legado). O app ignora kinds que não conhece.
    """
    now = datetime.now(timezone.utc)
    return {
        "schema": 1,
        "region": region["uf"],
        "name": region["name"],
        "version": version or next_version(now=now),
        "createdAt": now.isoformat(timespec="seconds"),
        "bounds": region["bounds"],
        "center": region["center"],
        "attribution": region.get("attribution", []),
        "files": [_entry(kind, p) for kind, p in files],
    }


def validate(m: dict) -> dict:
    """Mesmas regras do Manifest.parse do app: nomes únicos e seguros, tamanhos ≥ 0, bounds com 4 números, center com
    2+, área com slug e código IBGE de 7 dígitos. Falha aqui na publicação em vez de o pacote sumir no aparelho."""
    import re

    names = [f["name"] for f in m["files"]]
    problems = []
    if len(names) != len(set(names)):
        problems.append("nome de arquivo repetido")
    # mesma regex do Manifest.kt (NAME): contrato Python ↔ Kotlin
    problems += [f"nome inválido: {n}" for n in names if not re.fullmatch(r"[a-z0-9]+(?:[-_][a-z0-9]+)*\.(sqlite|pmtiles)", n)]
    problems += [f"tamanho negativo: {f['name']}" for f in m["files"] if f["size"] < 0]
    for f in m["files"]:
        t = f.get("transport")
        if t and (t.get("encoding") != "gzip" or t.get("name") != f["name"] + ".gz" or t.get("size", -1) < 0
                  or not re.fullmatch(r"[0-9a-f]{64}", t.get("sha256", ""))):
            problems.append(f"transporte inválido: {f['name']}")
    if len(m["bounds"]) != 4 or len(m["center"]) < 2:
        problems.append("bounds/center malformados")
    if "area" in m and (not re.fullmatch(r"[a-z0-9]+(-[a-z0-9]+)*", m["area"]) or not re.fullmatch(r"\d{7}", m.get("code", ""))):
        problems.append(f"área/código inválidos: {m.get('area')}/{m.get('code')}")
    if problems:
        raise ValueError("manifesto inválido: " + "; ".join(problems))
    return m


def build_area(area: dict, files: list[tuple[str, Path]], version: str | None = None) -> dict:
    """Manifesto de um município (shub_pipeline/areas.py), mesma chave e mesmo formato canônico do da região.

    area = {uf, id (slug), code (IBGE), name, bounds, center, attribution}. kinds: satellite_detail e addresses.
    """
    m = build({"uf": area["uf"], "name": area["name"], "bounds": area["bounds"], "center": area["center"],
               "attribution": area.get("attribution", [])}, files, version)
    m["area"] = area["id"]
    m["code"] = str(area["code"])
    return validate(m)


def build_world(info: dict, files: list[tuple[str, Path]], version: str | None = None) -> dict:
    """Manifesto do mapa padrão mundial (raiz do Drive, mapa_manifest.json): mesmo formato canônico e mesma chave do
    pacote da região, com `map` no lugar de `region` (o app lê pelo mesmo verificador). info = {name, bounds, center,
    attribution}; kind world_basemap."""
    now = datetime.now(timezone.utc)
    return validate({
        "schema": 1,
        "map": "mundi",
        "name": info["name"],
        "version": version or next_version(now=now),
        "createdAt": now.isoformat(timespec="seconds"),
        "bounds": info["bounds"],
        "center": info["center"],
        "attribution": info.get("attribution", []),
        "files": [_entry(kind, p) for kind, p in files],
    })


VOLATILE = ("version", "createdAt")


def same_content(previous: dict | None, m: dict) -> bool:
    """[previous] diz o mesmo que [m] fora a versão e a data? Então nada mudou e o anterior continua valendo (o app
    não vê "atualização" à toa); qualquer outra diferença (arquivo, limites, créditos, linhagem) gera versão nova."""
    def body(x: dict) -> dict:
        return {k: v for k, v in x.items() if k not in VOLATILE}
    return previous is not None and body(previous) == body(m)


def canonical(manifest: dict) -> bytes:
    return json.dumps(manifest, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")


def sign(manifest: dict, sk: SigningKey) -> tuple[bytes, str]:
    body = canonical(manifest)
    sig = sk.sign_deterministic(body, hashfunc=hashlib.sha256, sigencode=sigencode_der)
    return body, base64.b64encode(sig).decode()


def verify(body: bytes, sig_b64: str, public_der_b64: str) -> bool:
    vk = VerifyingKey.from_der(base64.b64decode(public_der_b64))
    try:
        return vk.verify(base64.b64decode(sig_b64), body, hashfunc=hashlib.sha256, sigdecode=sigdecode_der)
    except Exception:  # noqa: BLE001
        return False


def read_previous(path: Path) -> dict | None:
    """Manifesto já gerado em [path]; None se não existe ou não dá para ler (gera versão nova em vez de falhar)."""
    try:
        return json.loads(path.read_bytes())
    except (OSError, ValueError):
        return None


def signature_still_valid(path: Path, sk: SigningKey) -> bool:
    """A assinatura gravada ao lado de [path] confere com a chave de publicação ATUAL (troca de chave: assina de novo)."""
    sig = path.with_name(path.name + ".sig")
    try:
        return verify(path.read_bytes(), sig.read_text().strip(), public_key_b64(sk))
    except OSError:
        return False


def check_signature(body: bytes, sig_b64: str, sk: SigningKey) -> None:
    """Confere a assinatura recém-feita antes de gravar (checagem explícita: `assert` some com python -O)."""
    if not verify(body, sig_b64, public_key_b64(sk)):
        raise SigningKeyError("a assinatura recém-gerada não confere com a chave pública; nada foi gravado")
