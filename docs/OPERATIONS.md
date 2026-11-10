# Operação

Pré-requisitos no PC: JDK 17 (`C:\dev\jdk-17.0.2`), Android SDK, Python 3.12 (`pipeline/.venv`),
Node 20, `gcloud` autenticado (Drive) e `C:\dev\.env` com as variáveis abaixo.

| Variável (`C:\dev\.env`) | Uso |
|---|---|
| `SHUB_CLOUD_SYNC_URL` | URL do Worker (vai para o BuildConfig do app) |
| `SHUB_ADMIN_TOKEN` | rotas `/admin/*` (convites, aparelhos, registros) |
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
na próxima verificação no Wi-Fi (o catálogo do Worker tem cache de 60 s).

### 1.1 Importar dados por pasta (sem servidor, sem ativação)

Para testar sem o Worker: copie a pasta `.data/packages/<uf>/` **inteira** para o celular (cabo USB, cartão ou
Drive → "Fazer download"), sem renomear nada. Layout esperado (uma região por pasta, arquivos no primeiro nível):

```text
<pasta qualquer>/
  manifest_ro.json        manifesto assinado
  manifest_ro.json.sig    assinatura (Base64)
  rede_ro.sqlite  clientes_ro.sqlite  municipios_ro.sqlite
  padrao_ro.pmtiles  satelite_ro.pmtiles  detalhe_ro.pmtiles   (os que o manifesto listar)
```

No app: Home ou Atualizações → **Importar dados de uma pasta** → escolher a pasta → Usar esta pasta. O app confere a
assinatura, o tamanho e o SHA-256 de cada arquivo enquanto copia (~1 GB, com progresso e notificação) e só então troca
os dados. Arquivo faltando, tamanho diferente ou hash diferente: mensagem com o nome do arquivo e nada é alterado.
Uma nova importação copia só os arquivos que mudaram.

## 2. Worker

```bash
python tools/shub.py deploy          # roda os testes; se passarem, faz o deploy
```

Segredos do Worker (uma vez): `wrangler secret put GDRIVE_SA_EMAIL`, `GDRIVE_SA_KEY`, `SHUB_ADMIN_TOKEN`.

## 3. Aparelhos

```bash
python tools/shub.py invite --note "Fulano - Cacoal"   # gera link de uso único
python tools/shub.py devices                           # lista aparelhos
python tools/shub.py revoke <deviceId>                 # bloqueia (restore para desbloquear)
```

Ativação: abrir o link no celular com o sHub instalado e o Wi-Fi ligado → **Ativar**.

## 4. Nova versão do app

1. Suba `versionCode`/`versionName` em `android/app/build.gradle.kts` (2.x usa `major*10000 + minor*100 + patch`).
2. `cd android && ./gradlew test lint :app:assembleRelease`
3. `python tools/shub.py publish-app android/app/build/outputs/apk/release/app-release.apk`

Os aparelhos baixam no Wi-Fi e pedem para instalar (Atualizações → Instalar).

## 5. Instalação inicial num aparelho

APK de release por cabo (`adb install app-release.apk`) ou arquivo. Depois: link de convite → baixar dados no Wi-Fi.
