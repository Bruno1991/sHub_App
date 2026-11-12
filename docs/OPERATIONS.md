# Operação

Pré-requisitos no PC: JDK 17 (`C:\dev\jdk-17.0.2`), Android SDK, Python 3.12 (`pipeline/.venv`),
Node 20, `gcloud` autenticado (Drive) e `C:\dev\.env` com as variáveis abaixo.

| Variável (`C:\dev\.env`) | Uso |
|---|---|
| `SHUB_CLOUD_SYNC_URL` | URL do Worker (vai para o BuildConfig do app) |
| `SHUB_KEYSTORE_FILE`, `SHUB_KEYSTORE_PASSWORD`, `SHUB_KEY_ALIAS`, `SHUB_KEY_PASSWORD` | assinatura de release |
| `CloudeFlareAPIToken`, `CloudeFlareAccountID` | deploy do Worker |

Chaves privadas: `C:\dev\.secrets\shub-release.jks` (app) e `C:\dev\.secrets\shub-manifest-signing.pem` (manifestos).
**Sem a keystore não é possível atualizar o app já instalado. Sem a chave de manifesto, todos os apps precisam ser reinstalados.**
Guarde cópias fora do PC.

## 1. Atualizar os dados de uma região

Coloque as fontes em `.data/sources/<uf>/`: `rd_<uf>.gpkg`, `uc_<uf>.json`, `padrao_<uf>.pmtiles`, `satelite_<uf>.pmtiles`
e, opcional, `detalhe_<uf>.pmtiles` (satélite detalhado: raster WebP, PMTiles v3, ex.: CBERS-4A 2 m de Cacoal, z12–16).
Com o detalhe presente, o manifesto ganha o tipo `satellite_detail` e a atribuição "Imagem CBERS-4A © INPE (CC BY 4.0)";
no app ele é desenhado por cima do Sentinel-2 só dentro dos limites e zooms do arquivo.

```bash
cd pipeline
.venv/Scripts/python build_region.py --uf RO --ibge 11 --name "Rondônia"            # gera e assina
.venv/Scripts/python build_region.py --uf RO --ibge 11 --name "Rondônia" --publish  # gera, assina e publica
# só a base de clientes mudou:
.venv/Scripts/python build_region.py --uf RO --ibge 11 --name "Rondônia" --skip network municipalities --publish
```

A publicação envia só arquivos com MD5 diferente e o manifesto **por último**. Os aparelhos veem a nova versão
na próxima verificação no Wi-Fi (o catálogo do Worker tem cache de 60 s na memória e 5 min no KV; "Verificar atualizações" no app força a
releitura, no máximo uma vez a cada 20 s).

## 2. Worker

```bash
python tools/shub.py deploy          # roda os testes; se passarem, faz o deploy
```

Segredos do Worker (uma vez): `wrangler secret put GDRIVE_SA_EMAIL`, `GDRIVE_SA_KEY`.

```bash
python tools/shub.py status          # o que o Worker está servindo: regiões, versões e app
```

## 3. Nova versão do app

1. Suba `versionCode`/`versionName` em `android/app/build.gradle.kts` (2.x usa `major*10000 + minor*100 + patch`).
2. `cd android && ./gradlew test lint :app:assembleRelease`
3. `python tools/shub.py publish-app android/app/build/outputs/apk/release/app-release.apk`

Os aparelhos baixam no Wi-Fi e pedem para instalar (Atualizações → Instalar).

## 4. Instalação inicial num aparelho

Pelo link do `sHub_latest.apk` na raiz da pasta do Drive (o dono decide com quem compartilha), por cabo
(`adb install app-release.apk`) ou arquivo. Depois: Home → **Baixar dados** no Wi-Fi. Não há convite nem ativação.
