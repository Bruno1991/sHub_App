# sHub

Ferramentas de campo para eletricistas, **100% offline**. Dados e app atualizam no Wi-Fi sem cobrança; o que o
usuário manda baixar também pode ir pelos dados móveis (o app pergunta antes acima de 1 GB). A atualização
automática só usa Wi-Fi.

| Ferramenta | Para quê |
|---|---|
| **sGis** | Localizar elementos da rede elétrica e clientes no mapa offline: buscar UC/medidor/cliente/código/coordenada, ver as informações do banco, copiar e gerar rota no Google Maps. Mapa padrão do Brasil (Google Maps, da raiz do Drive) e, opcional, a camada satélite da UF mesclada por cima. |
| **sFoto** | Câmera técnica de campo com carimbo na foto e no vídeo: UTM, GEO, altitude, azimute, data/hora, endereço, nome e logo; avisa quando a posição do GPS é antiga; galeria com metadados e rota. |

## Como funciona

```text
pipeline/ (PC)                    server/worker (Cloudflare v9)       android/ (celular)
GPKG rede + JSON clientes   ──▶   Drive privado (Service Account) ──▶ baixa, confere a assinatura e o SHA-256
mapa do Brasil (Google) e        manifestos assinados (ECDSA P-256)  e troca os arquivos de uma vez;
endereços do IBGE (CNEFE)         rotas abertas (fase de testes)      tudo roda offline
satélite da UF
```

O pipeline prepara os pacotes já indexados e **confere tudo antes de assinar**; o celular só baixa, confere e usa.

**Fase atual: laboratório regional, só Rondônia.** Os dados ficam no Google Drive (teste com os eletricistas para
colher retorno). Se o app for adotado oficialmente, a origem e a entrega dos dados mudam; por isso tudo segue um
padrão (nomes, manifestos, esquemas). Ver [docs/PLAN.md](docs/PLAN.md#fase-atual-laboratório-regional-decisão-de-12112026).
Detalhes em [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Funções: [docs/FEATURES.md](docs/FEATURES.md).

## Estrutura

| Pasta | Conteúdo |
|---|---|
| `android/` | App Kotlin/Compose multi-módulo (`:app`, `:feature:*`, `:data:*`, `:core:*`) |
| `pipeline/` | Gera, confere, assina e publica os pacotes (Python 3.12); `experimental/` = ferramentas de mosaico |
| `server/worker/` | Cloudflare Worker v9: catálogo (regiões, municípios, pacote da raiz com mapa e endereços, app) e downloads |
| `tools/shub.py` | Administração: status do que está publicado, deploy, publicação do app (com tags de versão) |
| `config/` | Regiões (`regioes.toml`), fontes e créditos (`fontes.toml`) e as chaves **públicas** dos manifestos |
| `docs/` | Plano, arquitetura, operação, roteiros de incidente, segurança, testes, atualizações |

## Comandos rápidos

```bash
# app (debug e release) — JDK 17
cd android && ./gradlew test lint :app:assembleDebug :app:assembleRelease

# pipeline: testes (venv do projeto) e tudo da UF RO (gera, confere e assina)
cd pipeline && .venv/Scripts/python -m pytest -q tests
cd pipeline && .venv/Scripts/python build_uf.py --uf RO             # --publish envia ao Drive (com autorização)
cd pipeline && .venv/Scripts/python build_raiz.py                   # pacote da raiz: mapa do Brasil + endereços (--mapa <pmtiles> troca o mapa)

# Worker: testes (wrangler fixado no lockfile) + deploy; o que está publicado
cd server/worker && npm ci && npm test
python tools/shub.py deploy
python tools/shub.py status
```

Passo a passo completo em [docs/OPERATIONS.md](docs/OPERATIONS.md); incidentes em [docs/RUNBOOKS.md](docs/RUNBOOKS.md).

## Segredos

Nada sensível fica no repositório: URL do Worker, senhas da keystore e tokens da Cloudflare ficam em
`C:\dev\.env`; as chaves privadas (assinatura dos manifestos, keystore, Service Account) ficam em `C:\dev\.secrets\`.
Ver [docs/SECURITY.md](docs/SECURITY.md).
