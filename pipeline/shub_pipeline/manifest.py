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


def load_or_create_key(path: Path = DEFAULT_KEY) -> SigningKey:
    if path.exists():
        return SigningKey.from_pem(path.read_text())
    path.parent.mkdir(parents=True, exist_ok=True)
    sk = SigningKey.generate(curve=NIST256p)
    path.write_text(sk.to_pem().decode())
    return sk


def public_key_b64(sk: SigningKey) -> str:
    """Chave pública SPKI (DER) em Base64 — é o que vai no app."""
    return base64.b64encode(sk.get_verifying_key().to_der()).decode()


def build(region: dict, files: list[tuple[str, Path]], version: str | None = None) -> dict:
    """[files] = [(kind, caminho)].

    kinds: network, clients, municipalities, basemap (padrao_<uf>.pmtiles, vetorial), satellite
    (satelite_<uf>.pmtiles, Sentinel-2 da região) e satellite_detail (detalhe_<uf>.pmtiles, mosaico de alta
    resolução de parte da região, desenhado por cima do satellite). O app ignora kinds que não conhece.
    """
    now = datetime.now(timezone.utc)
    return {
        "schema": 1,
        "region": region["uf"],
        "name": region["name"],
        "version": version or now.strftime("%Y.%m.%d.%H%M"),
        "createdAt": now.isoformat(timespec="seconds"),
        "bounds": region["bounds"],
        "center": region["center"],
        "attribution": region.get("attribution", []),
        "files": [
            {"kind": kind, "name": p.name, "size": p.stat().st_size, "sha256": sha256(p)}
            for kind, p in files
        ],
    }


def build_area(area: dict, files: list[tuple[str, Path]], version: str | None = None) -> dict:
    """Manifesto de um município (shub_pipeline/areas.py), mesma chave e mesmo formato canônico do da região.

    area = {uf, id (slug), code (IBGE), name, bounds, center, attribution}. kinds: satellite_detail e addresses.
    """
    m = build({"uf": area["uf"], "name": area["name"], "bounds": area["bounds"], "center": area["center"],
               "attribution": area.get("attribution", [])}, files, version)
    m["area"] = area["id"]
    m["code"] = str(area["code"])
    return m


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
