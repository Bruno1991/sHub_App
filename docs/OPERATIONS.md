# Operação

Fase de laboratório regional (só RO, tudo no Google Drive; ver PLAN.md, "Fase atual"): não migrar o
armazenamento nem publicar outras UFs sem decisão do usuário. Manter o padrão de nomes e o layout do §1.1.

Pré-requisitos no PC: JDK 17 (`C:\dev\jdk-17.0.2`), Android SDK, Python 3.12 (`pipeline/.venv`, dependências em
`pipeline/requirements.txt`), Node 24 (`npm ci` em `server/worker`: wrangler fixado no `package-lock.json`), `gcloud`
autenticado (Drive) e `C:\dev\.env` com as variáveis abaixo. Incidentes (chave perdida, cota do Drive, rollback):
[RUNBOOKS.md](RUNBOOKS.md).

| Variável (`C:\dev\.env`) | Uso |
|---|---|
| `SHUB_CLOUD_SYNC_URL` | URL do Worker (vai para o BuildConfig do app) |
| `SHUB_KEYSTORE_FILE`, `SHUB_KEYSTORE_PASSWORD`, `SHUB_KEY_ALIAS`, `SHUB_KEY_PASSWORD` | assinatura de release |
| `CloudeFlareAPIToken`, `CloudeFlareAccountID` | deploy do Worker |

Chaves privadas: `C:\dev\.secrets\shub-release.jks` (app) e `C:\dev\.secrets\shub-manifest-signing.pem` (manifestos).
**Sem a keystore não é possível atualizar o app já instalado. Sem a chave de manifesto, todos os apps precisam ser reinstalados.**
Guarde cópias fora do PC (roteiro de backup e de troca de chave: RUNBOOKS.md §1).

## 1. Atualizar os dados de uma região

Coloque as fontes em `.data/sources/<uf>/`: `rede_<uf>.gpkg`, `clientes_<uf>.json` (os nomes antigos `rd_`/`uc_` ainda
são aceitos), `padrao_<uf>.pmtiles` (recortado sozinho se faltar, §1.3) e `satelite_<uf>.pmtiles` (camada satélite da
UF, opcional no app desde o 2.7.0; §1.6). `detalhe_<uf>.pmtiles` no pacote base é legado (até o 2.3.x): o satélite de
alta resolução é por município desde o 2.4.0 (§1.2).
O banco de endereço offline (`enderecos_<uf>.sqlite`, tipo `addresses`) usa o `padrao_<uf>.pmtiles` e as fontes do IBGE
`enderecos-cnefe_<uf>.zip`, `setores-ibge_<uf>.gpkg` e `bairros-ibge_<uf>.gpkg`, que o pipeline baixa sozinho se faltarem
(Censo 2022, dados públicos; atribuição no manifesto). RO: ~2–3 min.

**Nada é assinado sem conferência** (`shub_pipeline/checks.py`): cada banco é gravado em `<nome>.partial` e só troca
o anterior depois do `quick_check`; antes de assinar, cada banco passa de novo pelo `quick_check` e pelas tabelas e
contagens mínimas, e cada PMTiles pelo cabeçalho v3 (tipo de tile da camada, zooms, limites cruzando a área, arquivo
não truncado). Um problema para o build com o motivo e nada é assinado.

```bash
cd pipeline
.venv/Scripts/python build_uf.py --uf RO                 # tudo da UF (base + municípios do config/regioes.toml)
.venv/Scripts/python build_region.py --uf RO             # só o pacote base (nome e código vêm do regioes.toml)
.venv/Scripts/python build_region.py --uf RO --publish   # gera, assina e publica
# só a base de clientes mudou:
.venv/Scripts/python build_region.py --uf RO --skip network municipalities --publish
```

Rede, clientes e satélite da região são opcionais: sem a fonte, o arquivo fica fora do pacote (o app trata os três
como opcionais) ou, se já foi gerado antes, é mantido (publicar sem ele o apagaria dos celulares). Para tirar um deles
do pacote de propósito: `--remover network clients satellite_uf` (os celulares apagam o arquivo na próxima atualização).
Uma UF só com municípios + mapa padrão é válida (ex.: MT).
`--ibge`/`--name` continuam aceitos, mas precisam bater com o `config/regioes.toml` (a configuração é a fonte única).

A publicação envia só arquivos com MD5 diferente e o manifesto **por último**. Os aparelhos veem a nova versão
na próxima verificação no Wi-Fi (o catálogo do Worker tem cache de 60 s na memória e 5 min no KV; "Verificar atualizações" no app força a
releitura, no máximo uma vez a cada 20 s).

### 1.1 Pasta do Drive (energisa-data) e padrão de nomes

O padrão vale para todas as UFs e está em `pipeline/shub_pipeline/layout.py`:

```text
energisa-data/
  README.md                         o que há na pasta e o padrão de nomes (gerado)
  sHub_latest.apk, app_manifest.json(.sig)
  <uf>/                             sigla minúscula
    README.md                       pacote base, lista de municípios, versões (gerado a cada --publish)
    manifest_<uf>.json(.sig)        pacote base, entregue a todos: rede_/clientes_/municipios_<uf>.sqlite,
                                    padrao_/satelite_<uf>.pmtiles
    <município>/                    um pacote por município (slug: sem acento, minúsculo, com "-"; ex.: porto-velho)
      README.md                     o que há no pacote do município (gerado pelo build_area.py)
      manifest_<uf>_<município>.json(.sig)
      satelite-cbers4a_<uf>_<município>_z12-16.pmtiles   satélite de alta resolução (sMosaic, CBERS-4A 2 m)
      enderecos_<uf>_<município>.sqlite                  endereço offline do sFoto (recorte do banco da UF)
    fontes/                         entrada do pipeline; o Worker NUNCA entrega nada daqui
      README.md
      rede_<uf>.gpkg  clientes_<uf>.json  satelite-<origem>_<uf>_<recorte>_z<min>-<max>.mbtiles
```

Nomes: campos separados por `_`, palavras dentro de um campo por `-`, minúsculo e sem acento. Só o que o manifesto
assinado lista chega ao app; arquivos soltos na pasta da UF aparecem no README como "fora do padrão".

O pacote base vai para todo aparelho. Os municípios só vão para quem escolher no app (Atualizações → Municípios),
desde o 2.4.0 (Worker v7: `areas` em `/catalog` e `/regions/<uf>`). Apps 2.3.x ignoram as pastas de município.

### 1.2 Pacotes por município

**Ingestão automática (recomendada):** jogue os `.pmtiles` de satélite, com qualquer nome, em `.data/entrada/` e rode
`pipeline/ingest.py`. Ele lê cabeçalho, diretórios e metadados (ignora mapas padrão OSM/Protomaps como `padrao_mundi.pmtiles`,
detecta tipo de tile, zooms, limites, origem e UF pelo arquivo/metadados), descobre os municípios que o arquivo cobre em pelo
menos metade (malha do IBGE), recorta um PMTiles por município (preservando os já existentes com zoom maior, salvo com
`--substituir`) ou o polígono da UF inteira (`--modo estado` → `satelite_<uf>.pmtiles`) e chama o `build_area.py`. Um arquivo com
vários municípios vira vários pacotes. (Desde 13/11/2026 o usuário retirou, para testes, a trava de origem; ver SECURITY.md,
"Pendências conhecidas".) As origens com crédito definido estão em `SATELLITE_ORIGINS` (`shub_pipeline/areas.py`: cbers4a,
google, esri); `--origem` só sobrescreve quando informado explicitamente.

```bash
cd pipeline
.venv/Scripts/python ingest.py                                       # plano: o que faria com cada arquivo
.venv/Scripts/python ingest.py --apply                               # recorta por município e monta os pacotes
.venv/Scripts/python ingest.py --apply --modo estado                 # recorta o PMTiles da UF pelo polígono IBGE
.venv/Scripts/python ingest.py --apply --publish --canal teste       # recorta, empacota e publica no canal de teste
.venv/Scripts/python ingest.py --apply --publish                     # produção
```
Os arquivos processados vão para `.data/entrada/processados/<data-hora>/`.

#### Passo a passo manual

```bash
cd pipeline
# 1) banco de endereços da UF inteira (intermediário em .data/work/<uf>/), junto com o pacote base:
.venv/Scripts/python build_region.py --uf RO
# 2) satélite de cada município (sMosaic, ver s_Mosaic_Sat/docs/discovery/CACOAL_CBERS4A.md) em
#    .data/sources/<uf>/areas/<slug>/satelite-cbers4a_<uf>_<slug>_z12-16.pmtiles
# 3) recorta os endereços, junta o satélite, assina e publica (códigos IBGE dos municípios):
.venv/Scripts/python build_area.py --uf RO --ibge 11 --areas 1100205 1100122 1100023 1100304 1100049 --publish
```

O recorte de endereços leva ~110 m de margem além do limite do município (a consulta perto da divisa acha a rua do
vizinho) e é refeito a cada execução; como é determinístico, sem mudança real o SHA-256 é o mesmo e o manifesto
anterior é mantido (o app não acusa atualização à toa). O banco da UF inteira não é mais entregue.

Satélite: a atribuição do manifesto sai da origem no nome do arquivo (`satelite-<origem>_…`, `SATELLITE_ORIGINS` em
`shub_pipeline/areas.py`); origem sem crédito definido sai com o crédito genérico e sem linhagem. O PMTiles passa pela
conferência antes de assinar (raster, limites cruzando o município, não truncado).

Índice: no fim do `--publish`, o pipeline regrava `<uf>/areas_<uf>.json` com o manifesto assinado (Base64), a
assinatura e o ID do Drive de cada arquivo de cada município completo. O Worker lê só esse índice (uma leitura por
UF), então o catálogo cabe no limite de subrequisições do Worker com qualquer número de municípios. Município fora do
índice não aparece no app. `drive_layout.py --apply` também regrava o índice.

Publicação sem janela de inconsistência (`shub_pipeline/publish.py`, usado pelo `build_region`, `build_area` e
`drive_layout`):
1. restos da publicação anterior (`<nome>.old`, `<nome>.novo`) vão para a lixeira do Drive;
2. cada arquivo que mudou sobe como `<nome>.novo`, com **ID novo** (nada publicado muda enquanto sobe);
3. troca rápida de nomes: o atual vira `<nome>.old` (mesmo ID e conteúdo) e o novo assume o nome. Nos municípios o
   Worker serve por ID (índice), então o índice antigo vale até ser trocado. **No pacote base** o Worker acha os
   arquivos pelo nome: sobra uma janela de segundos (que o cache do KV pode guardar por até 5 min) em que o app
   recusa o arquivo pelo SHA-256 e tenta de novo; fechar exige índice com IDs também para o base (pendência do Worker);
4. manifesto e assinatura; 5. índice `areas_<uf>.json` (a cada município) e README.md.
Upload resumível com retomada em falha de rede. A chave de assinatura precisa existir e ser o par de uma das chaves
de `config/manifest_public_key.txt` (`load_signing_key`); senão a publicação é abortada (nunca se gera chave nova).
O Worker guarda o catálogo no KV (`catalog:v9`, fresco por 5 min; cada versão do Worker tem a sua chave) e, se o Drive falhar, serve o último bom mesmo vencido.

Desde o 2.5.0 (docs/UPDATES.md): cada `.sqlite` sobe também como `<nome>.sqlite.gz` (gzip determinístico, declarado em
`transport` no manifesto; os apps 2.4.x continuam baixando o cru). Canal de teste: acrescente `--canal teste` ao
`build_region.py`, `build_area.py` ou `tools/shub.py publish-app` para publicar em `energisa-data/teste/` (só os
aparelhos com o canal de teste ligado veem; o resto continua na produção). Fluxo recomendado: publicar no teste,
validar no A23, publicar de novo sem `--canal`.

Ordem na troca para o 2.4.0: publique os municípios e o app 2.4.0 **antes** do pacote base sem endereços. Um app
2.3.x que baixar o base novo perde `enderecos_<uf>.sqlite` e `detalhe_<uf>.pmtiles` (o `cleanup` apaga o que saiu
do manifesto) e só os recupera atualizando para o 2.4.0 e baixando os municípios.

```bash
cd pipeline
.venv/Scripts/python drive_layout.py              # mostra o plano
.venv/Scripts/python drive_layout.py --apply      # move soltos para fontes/, renomeia rd_/uc_, grava os README.md
.venv/Scripts/python drive_layout.py --apply --rename "ro:nome_atual.mbtiles=satelite-cbers4a_ro_cacoal_z12-16.mbtiles"
```

Nunca apaga nada; renomear e mover mantêm o ID do arquivo (links continuam valendo). Reorganizado em 12/11/2026:
`ro/rd_ro.gpkg` → `ro/fontes/rede_ro.gpkg` e `ro/uc_ro.json` → `ro/fontes/clientes_ro.json`. Em 12/11/2026 as camadas
do Google tinham sido retiradas; desde 13–15/11/2026 o operador autorizou recortes Google/Esri para uso operacional
interno (CLAUDE.md), com os termos dos provedores registrados como não revisados (`config/fontes.toml`).

### 1.3 Abrir uma UF nova (crescimento por configuração)

`config/regioes.toml` é a fonte única das regiões: nome, **cobertura** (obrigatória: `"uf"` ou lista de municípios)
e **áreas** (municípios com pacote próprio); o código IBGE da UF vem da sigla do bloco, e chave desconhecida é
recusada (um erro de digitação nunca vira "a UF inteira"). Abrir uma UF = acrescentar um bloco `[regiao.<uf>]` e rodar
`build_uf.py --uf <UF>`; nenhum código muda por UF. O comando obtém sozinho o que falta:

- malha de municípios, CNEFE e setores do IBGE (`municipios_<uf>.sqlite` e o banco de endereços intermediário, só
  dentro da cobertura);
- `padrao_<uf>.pmtiles`: recorte do build diário do Protomaps (basemap v4, o esquema do `MapStyle` do app) pelo
  polígono da cobertura com ~5 km de margem, até z15, com a ferramenta oficial `pmtiles` (go-pmtiles), que lê só os
  tiles da área por HTTP range (MT, Comodoro + Rondolândia: 8,7 MB em ~30 s). A cobertura fica gravada no arquivo
  (`shub:cobertura`): mudou a cobertura no TOML, o recorte é refeito sozinho; `--refazer-padrao` recorta de novo do
  build mais recente; o build usado fica na descrição do arquivo. É o 2º passo do `build_region`: sem ferramenta ou
  sem rede, ele para em segundos e nada é assinado (um manifesto sem mapa padrão o apagaria dos celulares);
- os pacotes das áreas (`build_area.py`), depois do pacote base.

Ferramenta `pmtiles` (fora do git, em `.data/bin/pmtiles.exe`, ou no PATH). Instalada em 13/11/2026: go-pmtiles
1.31.2, Windows x86_64, SHA-256 `a658baa4…e785a1` igual ao digest do asset no GitHub
(`gh api repos/protomaps/go-pmtiles/releases/tags/v1.31.2`). Para reinstalar:

```bash
gh release download v1.31.2 -R protomaps/go-pmtiles -p "go-pmtiles_1.31.2_Windows_x86_64.zip" -D .data/bin/dl
sha256sum .data/bin/dl/*.zip          # comparar com o "digest" do asset
unzip -o .data/bin/dl/*.zip pmtiles.exe -d .data/bin
```

Publicar uma UF nova continua exigindo autorização explícita (`build_uf.py --uf <UF> --publish --canal teste`, validar
no A23, depois sem `--canal`). Na fase de laboratório, abrir UF só a pedido do usuário (docs/PLAN.md).

### 1.4 Registro de fontes (linhagem)

`config/fontes.toml` diz de onde vem cada dado entregue: um bloco `[fonte.<id>]` com `nome`, `provedor`,
`atribuicao` (`""` = nada a creditar), `licenca` (a declarada pela fonte; `""` = não registrada), `conferida`
(`true` só depois de o usuário revisar a licença) e, no satélite por município, `origem` (o `<origem>` do nome
`satelite-<origem>_…`). O `build_region` e o `build_area` gravam em cada arquivo do manifesto a lista `sources` com
os ids das fontes (UPDATES.md §7); os créditos do pacote base saem do registro, na ordem dos blocos.

- Fonte nova: acrescentar o bloco antes de rodar o pipeline. Chave desconhecida é recusada, e toda fonte que o
  pipeline usa (`provenance.BY_KIND`) precisa estar no arquivo: o build para no início se faltar.
- Satélite de município com origem sem registro, ou com nome fora do padrão: o arquivo sai sem linhagem
  (`sources: []`) e o `build_area` avisa (`linhagem  <arquivo>: sem fonte registrada`). O passo 1 não recusa nada.
- Revisar licença ou conferência no TOML não muda os manifestos (eles levam só os ids); mudar um crédito muda o
  manifesto do pacote base na próxima geração.
- Não confundir com a pasta `<uf>/fontes/` do Drive (os insumos do pipeline, §1.1).
- Satélite da UF (`satelite_<uf>.pmtiles`): a fonte vem da origem que o próprio arquivo declara nos metadados
  (`attribution`/`description`: Copernicus/Sentinel, Google, Esri, CBERS → `origem` do registro). Sem declaração, sai
  sem linhagem nem crédito e o `build_region` avisa.

### 1.5 Mapa padrão mundial (2.7.0)

`mapa_mundi_osm.pmtiles` na **raiz** de `energisa-data/` (ao lado do APK) é a camada Padrão do app em qualquer região,
com manifesto assinado próprio `mapa_manifest.json(.sig)`:

```bash
cd pipeline
.venv/Scripts/python build_mundi.py                     # recorta as faixas do Protomaps e assina (só se faltar ou as regiões mudaram)
.venv/Scripts/python build_mundi.py --refazer           # recorta de novo do build mais recente
.venv/Scripts/python build_mundi.py --de mapa.pmtiles   # usa um mapa pronto (vetorial ou raster), conferido antes de assinar
.venv/Scripts/python build_mundi.py --publish --canal teste
```

Publicado em 16/11/2026: o mapa raster WebP z0-13 entregue pelo operador (`--de padrao_mundi.pmtiles`, crédito
"© OpenStreetMap contributors", fonte `osm-raster`). Um mapa entregue nunca é recortado por cima sem `--refazer`.

Recorte do Protomaps (sem `--de`), faixas: mundo z0-6, américas z7-8, brasil z9-10 e as regiões do `regioes.toml` z11-15 (com a margem do mapa padrão),
juntadas num arquivo só. Dados OSM pelo build do Protomaps: nada é baixado tile a tile do `tile.openstreetmap.org`
(a política de uso da OSMF proíbe download em massa). Saída em `.data/packages/mundi/`. O app o baixa junto com os
dados de qualquer região; "Atualizar tudo" e a atualização automática o trazem para quem já tem dados. O
`padrao_<uf>` continua no pacote da região (reserva e fonte das ruas do banco de endereços) até todos os aparelhos
estarem no 2.7.0.

### 1.6 Camada satélite da UF (2.7.0)

`<uf>/satelite_<uf>.pmtiles` (tipo `satellite_uf` no manifesto) é **opcional** no app: só quem pede (Atualizações →
Camada satélite) baixa e recebe as atualizações; no sGis ela se mescla com o mapa padrão (o padrão aparece onde não há
imagem). Apps < 2.7.0 ignoram o tipo (não baixam os GB sozinhos). Publicado em 16/11/2026 para RO: Google WebP z0-16,
892.060 tiles, ~14 GB (o Sentinel anterior está em `.data/backup/sentinel-2026-11-15/`). Para gerar a partir de
um mosaico (ferramentas em `pipeline/experimental/`, ver o README da pasta):

```bash
cd pipeline
.venv/Scripts/python experimental/sat_google_uf.py --uf ro --zmax 16 --so-contar     # estimativa: RO ≈ 892 mil tiles, ~15 GB
.venv/Scripts/python experimental/sat_google_uf.py --uf ro --zmax 16                 # retomável, rodadas limitadas
../.data/bin/pmtiles.exe convert ../.data/work/ro/satelite-google_ro_z0-16.mbtiles ../.data/sources/ro/satelite_ro.pmtiles
.venv/Scripts/python build_region.py --uf RO                                         # confere, credita pela origem e assina
```

O tamanho pesa: a camada inteira de RO em z16 passa de 10 GB no celular. Antes de publicar, avaliar o zoom máximo
(`experimental/mbtiles_zoom.py`) e o espaço dos aparelhos.

## 2. Worker

```bash
cd server/worker && npm ci           # wrangler da versão do package-lock (o deploy faz isso sozinho se faltar)
python tools/shub.py deploy          # roda os testes; se passarem, faz o deploy e cria a tag worker-deploy-<data>
```

O deploy só com autorização do usuário. Voltar uma versão: RUNBOOKS.md §3.

Segredos do Worker (uma vez): `wrangler secret put GDRIVE_SA_EMAIL`, `GDRIVE_SA_KEY`.

```bash
python tools/shub.py status          # o que o Worker está servindo: regiões, versões e app
```

## 3. Nova versão do app

1. Suba `versionCode`/`versionName` em `android/app/build.gradle.kts` (2.x usa `major*10000 + minor*100 + patch`).
2. `cd android && ./gradlew test lint :app:assembleRelease`
3. `python tools/shub.py publish-app android/app/build/outputs/apk/release/app-release.apk` (confere o APK, assina o
   manifesto, publica e cria a tag local `app-v<versão>` no commit atual; o push das tags só com autorização)

Os aparelhos baixam no Wi-Fi e pedem para instalar (Atualizações → Instalar).

## 4. Instalação inicial num aparelho

Pelo link do `sHub_latest.apk` na raiz da pasta do Drive (o dono decide com quem compartilha), por cabo
(`adb install app-release.apk`) ou arquivo. Depois: Home → **Baixar dados** no Wi-Fi. Não há convite nem ativação.
