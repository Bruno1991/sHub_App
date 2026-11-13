"""Gera do zero tudo o que uma UF tem em config/regioes.toml: pacote base (build_region.py) + municípios (build_area.py).

  .venv\\Scripts\\python.exe build_uf.py --uf MT                         # só gera, em ../.data/packages/mt/
  .venv\\Scripts\\python.exe build_uf.py --uf MT --publish --canal teste # gera e publica no canal de teste

Abrir uma UF nova: acrescentar [regiao.<uf>] no config/regioes.toml e rodar este comando. Fontes que faltam são
obtidas sozinhas (malha e CNEFE/setores do IBGE, mapa padrão recortado do Protomaps); rede elétrica, clientes e
satélite entram só se estiverem em ../.data/sources/<uf>/. Publicar exige autorização explícita do usuário.
"""
from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

from shub_pipeline import regions

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = Path(__file__).resolve().parent


def commands(region: regions.Region, publish: bool, canal: str, only: str | None, extra: list[str]) -> list[list[str]]:
    """Os comandos que a UF precisa, em ordem (o pacote base primeiro: ele gera o banco de endereços que as áreas recortam)."""
    tail = (["--publish"] if publish else []) + ["--canal", canal]
    out = []
    if only in (None, "base"):
        out.append([sys.executable, str(HERE / "build_region.py"), "--uf", region.uf.upper(), *tail, *extra])
    if only in (None, "areas") and region.areas:
        out.append([sys.executable, str(HERE / "build_area.py"), "--uf", region.uf.upper(), "--ibge", str(region.ibge),
                    "--areas", *region.areas, *tail])
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", required=True)
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod")
    ap.add_argument("--so", choices=["base", "areas"], help="só o pacote base ou só os municípios")
    ap.add_argument("--refazer-padrao", action="store_true", help="recorta de novo o mapa padrão (build_region.py)")
    a = ap.parse_args()
    region = regions.get(a.uf)
    cmds = commands(region, a.publish, a.canal, a.so, ["--refazer-padrao"] if a.refazer_padrao else [])
    if not cmds:   # só acontece com --so areas numa UF sem areas
        print(f"{region.uf.upper()} não tem areas no config/regioes.toml: nada a gerar", file=sys.stderr)
        return 1
    for cmd in cmds:
        print("$", " ".join(Path(c).name if i < 2 else c for i, c in enumerate(cmd)), flush=True)
        if subprocess.run(cmd, cwd=HERE).returncode:
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
