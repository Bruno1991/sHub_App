# Ferramentas experimentais de mosaico

Ferramentas operacionais que geram **mosaicos de satélite em MBTiles** a partir de servidores de tiles. Ficam fora do
pipeline assinado: nada daqui chega aos celulares sem passar pelo `build_region.py`/`build_area.py`, que conferem o
arquivo (`shub_pipeline/checks.py`) e assinam o manifesto.

Uso operacional interno autorizado pelo operador (`C:\dev\CLAUDE.md`: recortes Google/Esri para a equipe de campo).
Os termos de uso dos provedores não foram revisados (`config/fontes.toml`, `conferida = false`): é risco registrado,
não liberação para uso fora da equipe.

| Ferramenta | O que faz |
|---|---|
| `sat_google_uf.py` | Satélite Google da UF inteira (polígono IBGE), z0 até `--zmax` (padrão 16). |
| `sat_google_circuitos.py` | Satélite Google em zoom alto (z17) a até `--buffer-m` (500 m) dos vãos AT/MT/BT, UF em z14–16 e visão geral z0–13. |
| `mbtiles_zoom.py` | Recorta um MBTiles até um zoom máximo (ex.: z0–17 → z0–16). |
| `tiles.py` | Base comum: contas de tile, polígono da UF, MBTiles retomável, download com rodadas limitadas. |

O mapa padrão da UF (`padrao_<uf>`, Google camada "mapa", z0-16) e o satélite da UF do 2.8.0 **não** saem destas ferramentas:
são gerados no `s_Mosaic_Sat` por `tools/google_tiles.py` e copiados para `.data/sources/<uf>/`. Nada do OpenStreetMap é usado.

## Regras comuns

- **Caminhos por argumento.** Saída padrão em `.data/work/<uf>/` (fora do git, dentro de `C:\dev`); `--out` muda.
  Nada lê a Lixeira nem grava em `Downloads`.
- **Retomável.** O MBTiles é aberto em WAL; o que já está gravado não é baixado de novo. Interrompeu? Rode de novo.
- **Rodadas limitadas.** Cada tile tem poucas tentativas por rodada (pausa crescente em 429/5xx); o que falhar volta
  na rodada seguinte, até `--rodadas` (padrão 5). Depois disso o arquivo é finalizado mesmo assim (metadados +
  checkpoint do WAL: o `.mbtiles` sozinho fica completo), o total que faltou é mostrado e o código de saída é 2.
- **Antes de baixar, conte.** `--so-contar` calcula os tiles e estima o tamanho (≈18 KB por tile JPEG). Medido em
  15/11/2026 para RO: UF z0–16 ≈ 892 mil tiles (~15 GB); circuitos z17 + UF z14–16 ≈ 1,75 milhão (~30 GB).

## Do MBTiles ao app

```bat
cd pipeline
.venv\Scripts\python.exe experimental\sat_google_uf.py --uf ro --zmax 16
..\.data\bin\pmtiles.exe convert ..\.data\work\ro\satelite-google_ro_z0-16.mbtiles ..\.data\sources\ro\satelite_ro.pmtiles
.venv\Scripts\python.exe build_region.py --uf RO            REM confere, credita pela origem declarada e assina
.venv\Scripts\python.exe build_region.py --uf RO --publish  REM só com autorização do usuário
```

O satélite da UF é creditado pela origem que o próprio arquivo declara nos metadados (`attribution`/`description`:
Google, Esri, Copernicus/Sentinel, CBERS). As ferramentas daqui gravam `attribution = "Imagens © Google"`.

Dependências: as do pipeline (`../requirements.txt`) mais `requirements.txt` desta pasta.
