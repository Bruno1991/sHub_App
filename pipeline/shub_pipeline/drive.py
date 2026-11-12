"""Acesso à pasta privada do Google Drive (listar, baixar com retomada, enviar resumível).

Credencial: `gcloud auth print-access-token` da conta dona da pasta (nunca impressa nem gravada).
"""
from __future__ import annotations

import hashlib
import json
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from pathlib import Path

ROOT_FOLDER_ID = "1B2WlV5gcTLxf1E7smLwVIvqAMUz6VNg-"
GCLOUD = r"C:\google-cloud-sdk\bin\gcloud.cmd"
API = "https://www.googleapis.com/drive/v3"
UPLOAD = "https://www.googleapis.com/upload/drive/v3"
FOLDER_MIME = "application/vnd.google-apps.folder"


@dataclass
class DriveFile:
    id: str
    name: str
    size: int
    md5: str
    mime: str


class Drive:
    def __init__(self, token: str | None = None):
        self._token = token or self._gcloud_token()

    @staticmethod
    def _gcloud_token() -> str:
        out = subprocess.run(["cmd.exe", "/c", GCLOUD, "auth", "print-access-token"], capture_output=True, text=True)
        for line in reversed(out.stdout.splitlines()):
            line = line.strip()
            if line.startswith("ya29."):
                return line
        raise RuntimeError("gcloud não retornou token. Rode `gcloud auth login` com a conta dona da pasta.")

    def _req(self, url: str, method: str = "GET", data: bytes | None = None, headers: dict | None = None):
        h = {"Authorization": f"Bearer {self._token}", **(headers or {})}
        return urllib.request.urlopen(urllib.request.Request(url, data=data, method=method, headers=h), timeout=120)

    def _json(self, url: str, method: str = "GET", body: dict | None = None) -> dict:
        data = json.dumps(body).encode() if body is not None else None
        with self._req(url, method, data, {"Content-Type": "application/json"} if body is not None else None) as r:
            return json.loads(r.read())

    def list(self, folder_id: str) -> list[DriveFile]:
        q = urllib.parse.urlencode({
            "q": f"'{folder_id}' in parents and trashed = false",
            "fields": "files(id,name,size,md5Checksum,mimeType)", "pageSize": 1000,
            "supportsAllDrives": "true", "includeItemsFromAllDrives": "true",
        })
        files = self._json(f"{API}/files?{q}")["files"]
        return [DriveFile(f["id"], f["name"], int(f.get("size", 0)), f.get("md5Checksum", ""), f["mimeType"]) for f in files]

    def folder(self, name: str, parent: str = ROOT_FOLDER_ID, create: bool = False) -> str | None:
        for f in self.list(parent):
            if f.mime == FOLDER_MIME and f.name == name:
                return f.id
        if not create:
            return None
        return self._json(f"{API}/files?supportsAllDrives=true", "POST", {"name": name, "mimeType": FOLDER_MIME, "parents": [parent]})["id"]

    def download(self, f: DriveFile, dest: Path, chunk: int = 8 << 20) -> Path:
        dest.parent.mkdir(parents=True, exist_ok=True)
        if dest.exists() and dest.stat().st_size == f.size and md5(dest) == f.md5:
            return dest
        part = dest.with_suffix(dest.suffix + ".part")
        for attempt in range(1, 7):
            have = part.stat().st_size if part.exists() else 0
            try:
                with self._req(f"{API}/files/{f.id}?alt=media&supportsAllDrives=true",
                               headers={"Range": f"bytes={have}-"} if have else None) as r, open(part, "ab" if have else "wb") as out:
                    while b := r.read(chunk):
                        out.write(b)
                break
            except (urllib.error.URLError, TimeoutError) as e:
                print(f"  retry {attempt}: {e}", flush=True)
                time.sleep(3 * attempt)
        if f.md5 and md5(part) != f.md5:
            part.unlink()
            raise RuntimeError(f"MD5 divergente em {f.name}")
        part.replace(dest)
        return dest

    def read_bytes(self, file_id: str) -> bytes:
        """Conteúdo de um arquivo pequeno (manifestos)."""
        with self._req(f"{API}/files/{file_id}?alt=media&supportsAllDrives=true") as r:
            return r.read()

    def trash(self, file_id: str) -> dict:
        """Manda para a lixeira do Drive (recuperável por 30 dias), nunca apaga de vez."""
        return self._json(f"{API}/files/{file_id}?supportsAllDrives=true&fields=id,name,trashed", "PATCH", {"trashed": True})

    def update(self, file_id: str, name: str | None = None, add_parent: str | None = None, remove_parent: str | None = None) -> dict:
        """Renomeia e/ou move um arquivo (mesmo ID: links e permissões continuam valendo)."""
        q = {"supportsAllDrives": "true", "fields": "id,name,parents"}
        if add_parent:
            q["addParents"] = add_parent
        if remove_parent:
            q["removeParents"] = remove_parent
        return self._json(f"{API}/files/{file_id}?{urllib.parse.urlencode(q)}", "PATCH", {"name": name} if name else {})

    def upload_text(self, text: str, folder_id: str, name: str, content_type: str = "text/markdown") -> str:
        """Grava um arquivo de texto pequeno (ex.: README.md), substituindo o de mesmo nome."""
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / name
            p.write_text(text, encoding="utf-8", newline="\n")
            return self.upload(p, folder_id, name, content_type=content_type)

    def upload(self, path: Path, folder_id: str, name: str | None = None, chunk: int = 32 << 20,
               content_type: str = "application/octet-stream") -> str:
        name = name or path.name
        existing = next((f for f in self.list(folder_id) if f.name == name and f.mime != FOLDER_MIME), None)
        if existing and existing.md5 == md5(path):
            return existing.id
        size = path.stat().st_size
        meta = json.dumps({"name": name} if existing else {"name": name, "parents": [folder_id]}).encode()
        url = f"{UPLOAD}/files/{existing.id}?uploadType=resumable&supportsAllDrives=true" if existing else \
            f"{UPLOAD}/files?uploadType=resumable&supportsAllDrives=true"
        with self._req(url, "PATCH" if existing else "POST", meta, {
            "Content-Type": "application/json; charset=UTF-8", "X-Upload-Content-Length": str(size),
            "X-Upload-Content-Type": content_type}) as r:
            session = r.headers["Location"]
        sent = 0
        with open(path, "rb") as fh:
            while sent < size:
                data = fh.read(chunk)
                end = sent + len(data) - 1
                req = urllib.request.Request(session, data=data, method="PUT",
                                             headers={"Content-Length": str(len(data)), "Content-Range": f"bytes {sent}-{end}/{size}"})
                try:
                    with urllib.request.urlopen(req, timeout=600) as r:
                        return json.loads(r.read() or b"{}").get("id", existing.id if existing else "")
                except urllib.error.HTTPError as e:
                    if e.code != 308:
                        raise
                sent = end + 1
        return existing.id if existing else ""


def md5(path: Path) -> str:
    h = hashlib.md5()
    with open(path, "rb") as f:
        while b := f.read(8 << 20):
            h.update(b)
    return h.hexdigest()


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while b := f.read(8 << 20):
            h.update(b)
    return h.hexdigest()
