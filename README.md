# sHub

Ferramentas de campo para eletricistas, **100% offline**. Dados e app são atualizados **somente pelo Wi-Fi**.

| Ferramenta | Para quê |
|---|---|
| **sGis** | Mapa offline (padrão, satélite, híbrido) com a rede elétrica: identificar ativo, buscar UC/medidor/cliente/código/coordenada, coletar ponto/linha/área com encaixe na rede, rastro GPS, medir, anomalias, favoritos, exportar GeoJSON/KML/CSV. |
| **sFoto** | Câmera com carimbo gravado na foto: data/hora, UTM SIRGAS 2000, altitude, velocidade, bússola, município (IBGE), **mini mapa offline com a rede**, ativo/UC, textos salvos, logo, nº sequencial; carimba fotos da galeria. |

## Como funciona

```text
pipeline/ (PC)                    server/worker (Cloudflare)          android/ (celular)
GPKG rede + JSON clientes   ──▶   Drive privado (Service Account) ──▶ baixa só no Wi-Fi, confere SHA-256
PMTiles padrão/satélite           manifesto assinado (ECDSA P-256)    e assinatura, troca os arquivos
malha IBGE                        convites, aparelhos, /upload        de uma vez; tudo roda offline
```

O servidor prepara pacotes por região já indexados; o celular só baixa, confere e usa.
Detalhes em [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Funções comparadas ao QField e ao Timestamp: [docs/FEATURES.md](docs/FEATURES.md).

## Estrutura

| Pasta | Conteúdo |
|---|---|
| `android/` | App Kotlin/Compose multi-módulo (`:app`, `:feature:*`, `:data:*`, `:core:*`) |
| `pipeline/` | Gera e publica o pacote de uma região (Python 3.12) |
| `server/worker/` | Cloudflare Worker v4: ativação, catálogo, downloads, registros de campo |
| `tools/shub.py` | Administração: convites, aparelhos, registros, deploy, publicação do app |
| `config/` | Chave **pública** de verificação dos manifestos (embutida no app) |
| `docs/` | Plano, arquitetura, operação, segurança, testes |

## Comandos rápidos

```bash
# app (debug) — JDK 17
cd android && ./gradlew test lint :app:assembleDebug

# pacote da região RO (gera, assina e publica no Drive)
cd pipeline && python build_region.py --uf RO --ibge 11 --name "Rondônia" --publish

# Worker: testes + deploy;  convite para um aparelho
python tools/shub.py deploy
python tools/shub.py invite --note "Equipe Cacoal"
```

Passo a passo completo em [docs/OPERATIONS.md](docs/OPERATIONS.md).

## Segredos

Nada sensível fica no repositório: URL do Worker, senhas da keystore, token de administração e tokens da
Cloudflare ficam em `C:\dev\.env`; as chaves privadas ficam em `C:\dev\.secrets\`. Ver [docs/SECURITY.md](docs/SECURITY.md).
