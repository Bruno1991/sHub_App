# Operação

Fase de laboratório regional (só RO, tudo no Google Drive; ver PLAN.md, "Fase atual"): não migrar o
armazenamento nem publicar outras UFs sem decisão do usuário. Manter o padrão de nomes e o layout do §1.1.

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

Coloque as fontes em `.data/sources/<uf>/`: `rede_<uf>.gpkg`, `clientes_<uf>.json` (os nomes antigos `rd_`/`uc_` ainda
são aceitos), `padrao_<uf>.pmtiles`, `satelite_<uf>.pmtiles`
e, opcional, `detalhe_<uf>.pmtiles` (satélite detalhado: raster WebP, PMTiles v3, ex.: CBERS-4A 2 m de Cacoal, z12–16).
O banco de endereço offline (`enderecos_<uf>.sqlite`, tipo `addresses`) usa o `padrao_<uf>.pmtiles` e as fontes do IBGE
`enderecos-cnefe_<uf>.zip`, `setores-ibge_<uf>.gpkg` e `bairros-ibge_<uf>.gpkg`, que o pipeline baixa sozinho se faltarem
(Censo 2022, dados públicos; atribuição no manifesto). RO: ~2–3 min.

Com o detalhe presente, o manifesto ganha o tipo `satellite_detail` e a atribuição "Imagem CBERS-4A © INPE (CC BY 4.0)";
no app ele é desenhado por cima do Sentinel-2 só dentro dos limites e zooms do arquivo.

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
do pacote de propósito: `--remover network clients satellite` (os celulares apagam o arquivo na próxima atualização).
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
`pipeline/ingest.py`. Ele lê o cabeçalho e os metadados (tipo de tile, zooms, limites, origem), descobre os municípios
que o arquivo cobre em pelo menos metade (malha do IBGE), recorta um PMTiles por município com o nome padrão e chama o
`build_area.py`. Um arquivo com vários municípios vira vários pacotes. (Desde 13/11/2026 o usuário retirou, para testes,
a trava de origem descrita a seguir; ver SECURITY.md, "Pendências conhecidas".) Só entra origem com licença conferida
(`SATELLITE_ORIGINS` em `shub_pipeline/areas.py`; o sMosaic grava a licença nos metadados, então o CBERS-4A é
reconhecido sozinho); o resto é recusado com o motivo.

```bash
cd pipeline
.venv/Scripts/python ingest.py                                       # plano: o que faria com cada arquivo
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

Satélite: só entra imagem de origem com licença conferida (`SATELLITE_ORIGINS` em `build_area.py`, hoje só
`cbers4a`); a atribuição do manifesto sai da origem no nome do arquivo. Outra origem é recusada.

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
   recusa o arquivo pelo SHA-256 e tenta de novo; fechar exige índice com IDs também para o base (Worker v8);
4. manifesto e assinatura; 5. índice `areas_<uf>.json` (a cada município) e README.md.
Upload resumível com retomada em falha de rede. A chave de assinatura precisa existir e ser o par de
`config/manifest_public_key.txt` (`load_signing_key`); senão a publicação é abortada (nunca se gera chave nova).
O Worker guarda o último catálogo bom no KV (`catalog:v7:last-good`) e o serve se o Drive falhar.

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
`ro/rd_ro.gpkg` → `ro/fontes/rede_ro.gpkg` e `ro/uc_ro.json` → `ro/fontes/clientes_ro.json`. Camadas do Google não
são usadas no sHub (decisão de 12/11/2026); o MBTiles do Google que estava em `ro/` foi enviado para a lixeira do Drive.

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
