# sHub

Ferramentas de campo para eletricistas, **100% offline**. Dados e app são atualizados **somente pelo Wi-Fi**.

| Ferramenta | Para quê |
|---|---|
| **sGis** | Localizar elementos da rede elétrica e clientes no mapa offline (padrão ou satélite): buscar UC/medidor/cliente/código/coordenada, ver as informações do banco, copiar e gerar rota no Google Maps. |
| **sFoto** | Câmera técnica de campo com carimbo na foto e no vídeo: UTM, GEO, altitude, azimute, data/hora, endereço, nome e logo; galeria com metadados e rota. |

## Como funciona

```text
pipeline/ (PC)                    server/worker (Cloudflare)          android/ (celular)
GPKG rede + JSON clientes   ──▶   Drive privado (Service Account) ──▶ baixa só no Wi-Fi, confere SHA-256
PMTiles padrão/satélite           manifesto assinado (ECDSA P-256)    e assinatura, troca os arquivos
malha IBGE                        rotas abertas (fase de testes)      de uma vez; tudo roda offline
```

O servidor prepara pacotes por região já indexados; o celular só baixa, confere e usa.

**Fase atual: laboratório regional, só Rondônia.** Os dados ficam no Google Drive (teste com os eletricistas para
colher retorno). Se o app for adotado oficialmente, a origem e a entrega dos dados mudam; por isso tudo segue um
padrão (nomes, manifestos, esquemas). Ver [docs/PLAN.md](docs/PLAN.md#fase-atual-laboratório-regional-decisão-de-12112026).
Detalhes em [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Funções: [docs/FEATURES.md](docs/FEATURES.md).

## Estrutura

| Pasta | Conteúdo |
|---|---|
| `android/` | App Kotlin/Compose multi-módulo (`:app`, `:feature:*`, `:data:*`, `:core:*`) |
| `pipeline/` | Gera e publica o pacote de uma região (Python 3.12) |
| `server/worker/` | Cloudflare Worker v5: catálogo e downloads, sem ativação (fase de testes) |
| `tools/shub.py` | Administração: status do que está publicado, deploy, publicação do app |
| `config/` | Chave **pública** de verificação dos manifestos (embutida no app) |
| `docs/` | Plano, arquitetura, operação, segurança, testes |

## Comandos rápidos

```bash
# app (debug) — JDK 17
cd android && ./gradlew test lint :app:assembleDebug

# tudo da UF RO (pacote base + municípios do config/regioes.toml; gera, assina e publica no Drive)
cd pipeline && python build_uf.py --uf RO --publish

# Worker: testes + deploy;  o que está publicado
python tools/shub.py deploy
python tools/shub.py status
```

Passo a passo completo em [docs/OPERATIONS.md](docs/OPERATIONS.md).

## Segredos

Nada sensível fica no repositório: URL do Worker, senhas da keystore, token de administração e tokens da
Cloudflare ficam em `C:\dev\.env`; as chaves privadas ficam em `C:\dev\.secrets\`. Ver [docs/SECURITY.md](docs/SECURITY.md).
