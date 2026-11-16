# Entrega de atualizações (2.5.0–2.8.0 / Worker v8–v9)

Contrato entre `pipeline/`, `server/worker` e `android/` para a entrega de dados e do app. Fase de laboratório (só RO,
Google Drive + Worker; ver PLAN.md, "Fase atual"): tudo aqui funciona dentro do Drive e é compatível com os apps
2.4.x, que ignoram os campos novos.

## 1. Compressão no transporte (gzip)

Bancos SQLite comprimem bem (rede 380 → 101 MB, clientes 20 → 9 MB); PMTiles não (já comprimidos por tile) e vão crus.

No manifesto assinado, cada arquivo pode ter `transport`:

```json
{"kind": "network", "name": "rede_ro.sqlite", "size": 379973632, "sha256": "<do arquivo instalado>",
 "transport": {"encoding": "gzip", "name": "rede_ro.sqlite.gz", "size": 105600000, "sha256": "<do .gz>"}}
```

- O `.gz` fica no Drive ao lado do arquivo cru (o cru continua lá para os apps 2.4.x). Nome do `.gz` = nome do
  arquivo + `.gz` (regex do app: `NAME` + `\.gz`).
- O Worker libera o link do `transport.name` também (está declarado no manifesto assinado).
- App 2.5.0+: se há `transport` com `encoding == "gzip"` e link para ele, baixa o `.gz` (retomável), confere o
  `transport.sha256`, descomprime em streaming para o `.partial` final conferindo o `sha256` do arquivo cru e só então
  instala. Sem `transport` (ou sem link), baixa o cru como antes. Encoding desconhecido = ignorado (usa o cru).
- O pipeline gera o `.gz` de forma determinística (`gzip` sem nome nem data no cabeçalho, `mtime=0`), só para `.sqlite`.

## 2. Catálogo condicional (ETag)

- `/catalog` responde com `ETag: "<sha256 do corpo, 32 hex>"` e respeita `If-None-Match` → `304` sem corpo (também
  com `?force=1`: força a releitura do Drive, mas se nada mudou responde 304).
- O app guarda o último corpo do catálogo e o ETag em `files/catalog/<canal>.json` (+ `.etag`) e reaproveita no 304.
  As assinaturas continuam sendo conferidas a cada uso (o corpo guardado é só um cache).

## 3. Canal de teste

- Drive: pasta `teste/` na raiz de `energisa-data`, com o MESMO layout (`teste/sHub_latest.apk`, `teste/app_manifest.json`,
  `teste/ro/manifest_ro.json`, `teste/ro/areas_ro.json`, `teste/ro/<município>/…`). Nada lá é obrigatório.
- Worker: `/catalog?canal=teste` = catálogo de produção **sobreposto** pelo de teste: app de teste se existir; base da
  UF de teste se existir; cada município de teste substitui o de mesmo id. Downloads: IDs dos dois catálogos.
  Cache e ETag separados por canal. Sem a pasta `teste/`, o canal de teste é igual à produção.
- Pipeline: `--canal teste` em `build_region.py`, `build_area.py` e `tools/shub.py publish-app` publica em `teste/`.
- App: Configurações → Sobre → tocar 7 vezes na versão liga o "modo de testes", que mostra o ajuste "Canal de teste".
  O canal vai como `?canal=teste` em todas as chamadas de catálogo. Desligar volta para produção (dados instalados
  continuam; o app não volta versão: `PackageSync.isDowngrade`).

## 4. Atualização automática em segundo plano (app)

- WorkManager, trabalho periódico (a cada 6 h; a primeira rodada assim que as condições forem atendidas) com `NetworkType.UNMETERED`: verifica o catálogo (ETag).
- Se o usuário ligou "Atualizar automaticamente" (padrão: ligado), baixa e instala sozinho só o que ele já tem
  (pacote base da região ativa + municípios baixados), com `UNMETERED` + `requiresCharging` + `storageNotLow`
  (padrão: "Só quando estiver carregando" ligado). O APK nunca é instalado sozinho (o Android exige toque):
  é baixado e uma notificação "Atualização do sHub pronta" leva à instalação.
- Só Wi-Fi sem cobrança (`NetAccess.WIFI_ONLY`), mesmo com dados móveis por perto; não roda com download do usuário
  na fila (fica para a próxima rodada).
- Download iniciado pelo usuário: fila do `SyncManager` com o `SyncService` em primeiro plano (§8), com tratamento de
  recusa do sistema (Android 12+: `ForegroundServiceStartNotAllowedException`; Android 15: limite diário de 6 h): sem
  o serviço, o download continua enquanto o processo do app vive.
- Antes de baixar: espaço livre (`StorageManager`/`usableSpace`) ≥ pendente (tamanho de transporte + tamanho final
  quando comprimido) + 10 % + 200 MB; senão, mensagem clara em pt-BR com quanto falta.

## 5. Robustez do download (app)

- Tentativas: zera a contagem quando a rodada avançou bytes; erro permanente (404/410/416) não é repetido; 404 → relê o
  catálogo e continua o mesmo parcial pelo link novo se o SHA-256 for o mesmo.
- Toda rede exige `NET_CAPABILITY_VALIDATED` (portal cativo não conta). Resposta 200 a um pedido com Range só
  zera o parcial se `Content-Length` == tamanho esperado e o tipo não for texto/HTML.
- SHA-256 calculado durante o download (sem reler o arquivo); `fsync` antes de instalar.
- Erros mostrados ao usuário sempre em pt-BR.

## 6. Versões

App 2.6.0 (versionCode 20600; 2.5.0 = 20500). Worker v8. Manifesto continua `schema: 1` (campos novos são opcionais).

## 7. Linhagem das fontes (passo 1 da estrutura de dados, 14/11/2026)

`config/fontes.toml` registra cada fonte: nome, provedor, crédito (`atribuicao`), licença declarada e se foi
conferida. Antes de assinar, o pipeline (`pipeline/shub_pipeline/provenance.py`) grava em cada arquivo do manifesto,
do pacote base e de cada município, os ids das fontes de que ele foi feito:

```json
{"kind": "addresses", "name": "enderecos_mt_comodoro.sqlite", "size": 1500000, "sha256": "…",
 "sources": ["ibge-censo-2022"]}
```

- Pelo tipo do arquivo (`provenance.BY_KIND`). Satélite por município: a fonte cuja `origem` é a escrita no nome
  padrão `satelite-<origem>_…`; origem sem registro, ou nome fora do padrão, sai com `[]` e um aviso no build (sem
  palpite de origem).
- O manifesto leva só os ids: o registro fica no config (o catálogo do passo 3 o levará junto). Assim, revisar uma
  licença no TOML não gera versão nova de pacote.
- Nada aqui é regra: licença e conferência são só dados, e a política que os usar fica num ponto só, na publicação
  (passo 6, quando a adoção oficial pedir).
- `attribution` continua com os mesmos textos e a mesma ordem. No pacote base ele já sai do registro (na ordem dos
  blocos do TOML); nos municípios, ainda de `shub_pipeline/areas.py`. Um teste confere que os textos são os mesmos.
- O app 2.5 e o Worker v8 ignoram o campo: `PackagesTest` verifica e lê um manifesto real assinado com a linhagem.
- Município: o manifesto anterior só é mantido se nada mudou além de `version`/`createdAt`. Por isso cada município
  ganha versão nova uma vez, com os mesmos arquivos; no app ela aparece uma vez com "nada a baixar".
- Versão sempre maior que a anterior (o app compara o texto e só aceita versão maior): gerado de novo no mesmo
  minuto, o manifesto ganha os segundos (`aaaa.mm.dd.hhmmss`), o que mantém ordem de texto = ordem de data.

## 8. Downloads pedidos pelo usuário (app 2.6.0, 14/11/2026)

- **Fila.** O `SyncManager` põe cada pacote (base de uma região, município, mapa padrão, APK) numa fila (`DownloadQueue`, desde o 2.7.0) e baixa até 3 ao mesmo
  tempo (`MAX_PARALLEL`), cada um com o seu progresso e um "x" para cancelar; o mesmo pacote nunca entra duas vezes.
  Verificação e remoção são exclusivas: não começam com download na fila, e a fila espera elas terminarem (a limpeza de
  parciais nunca corre junto com um download). O espaço livre é conferido somando o que os downloads em andamento ainda
  vão ocupar (`PackageSync.checkSpace`). Municípios da mesma região leem `/regions/<uf>` uma vez (2 min).
- **Segundo plano.** `SyncService` em primeiro plano (`dataSync`) com WakeLock parcial enquanto houver fila: o
  download continua com a tela bloqueada ou o app minimizado. A notificação mostra o progresso total, "Cancelar" e,
  quando o Wi-Fi cai num download grande, "Usar dados móveis". Android 15: no limite diário de 6 h do `dataSync`
  (`onTimeout`) a fila para e retoma depois, do mesmo byte.
- **Rede por pedido** (`NetAccess`). O Wi-Fi sem cobrança vale sempre; dados móveis (ou outra rede com cobrança) só nos
  downloads e verificações que o usuário pediu. Regra (`MobileData`, testada em `DownloadsTest`):
  - numa rede com cobrança, se o total (com o que já está na fila) passa de 1 GB, o app pergunta antes de começar;
  - pedido de até 1 GB começado no Wi-Fi segue pelos dados se o Wi-Fi cair; acima disso, para e pergunta ("O Wi-Fi
    caiu: faltam X"), na tela e na notificação;
  - a liberação vale até a fila esvaziar.
  A atualização automática (§4) e o endereço do sFoto (Geocoder, `UnmeteredWifi`) continuam só no Wi-Fi sem cobrança.
- **Tela.** Atualizações ficou curta: resumo, downloads, atualizações, "No aparelho" (municípios numa linha recolhida,
  com Remover) e "Adicionar municípios", que abre um seletor com busca, caixas de marcar ("Marcar todos" da busca) e
  "Baixar N · tamanho". Os municípios de todas as regiões instaladas aparecem juntos. A Home não mostra região nem
  estado: só "App x · N municípios · tamanho no aparelho" (2.8.0: "App x" e os municípios baixados, sem o tamanho).

## 9. Camadas do mapa (app 2.7.0 / Worker v9, decisão do usuário em 15/11/2026)

- **Mapa padrão mundial (2.7.0; descartado no 2.8.0, ver §10).** `mapa_mundi_osm.pmtiles` (histórico) na raiz do Drive, com manifesto assinado próprio
  (`mapa_manifest.json`: `map: "mundi"` no lugar de `region`, mesma chave, kind `world_basemap`). O Worker v9 o entrega
  em `map` do `/catalog` (manifesto em Base64, assinatura e links só do que ele declara); apps antigos ignoram o campo.
  O app o guarda em `files/regions/_mapas/mundi/` com a mesma troca atômica (nunca vira região nem região ativa), o
  baixa junto com os dados de qualquer região e o atualiza no "Atualizar tudo" e na atualização automática. É a camada
  Padrão do sGis em qualquer região; o `padrao_<uf>` fica de reserva.
- **Camada satélite opcional.** `satelite_<uf>.pmtiles` continua no manifesto da região, com o tipo **`satellite_uf`**
  (até o 2.6 era `satellite`, baixado com o pacote): os apps < 2.7.0 não conhecem o tipo e o ignoram — nunca baixam os
  GB da camada sozinhos, nem pela atualização automática — e perdem o Sentinel antigo (sai do manifesto que eles
  entendem). O 2.7.0 lê os dois tipos como a camada, que só entra no que baixar e atualizar se o usuário pediu (marca
  em `files/regions/_satelite/<uf>`). O pedido usa o mesmo alvo da fila do pacote
  da região (nunca dois downloads do mesmo pacote); "Agora não" no aviso de tamanho, cancelar ou falhar sem instalar
  desfazem o pedido (também cancelado ainda na fila). Satélite antigo não pedido (o Sentinel do 2.6) com versão nova
  no servidor é avisado na verificação ("tem versão nova… a atual sai na próxima atualização dos dados") e apagado na
  instalação seguinte; a linha mostra Atualizar e Remover. Remover tira só a camada. No sGis o satélite se mescla com o padrão (o padrão aparece onde não há imagem).
- **Ao abrir o app** o sGis começa no Padrão; a escolha de Satélite vale até o app fechar.
- **Tipo do mapa pelo cabeçalho.** O app lê o tipo de tile do PMTiles (byte 99): vetorial usa o estilo do sGis; raster
  é desenhado como imagem (o mapa do Google do 2.8.0 é raster, sem rótulos próprios do app).

## 10. Tudo por UF (app 2.8.0 / Worker v9, decisão do usuário em 16/11/2026)

- **Raiz do Drive**: só `sHub_latest.apk` + `app_manifest.json(.sig)`. Um pacote da raiz com mapa e endereços foi feito e
  descartado no mesmo dia. O app ainda lê um `mapa_manifest.json` da raiz se existir (compatível com o 2.7.0); o pipeline
  não o gera mais.
- **Pacote da UF** (`manifest_<uf>.json(.sig)`): `rede_<uf>`, `clientes_<uf>`, `enderecos_<uf>.sqlite` (CNEFE 2022 com
  bairro, urbano/rural e município por setor), `padrao_<uf>.pmtiles` (tipo `basemap_uf`: agora o mapa do Google, raster z0-16, polígono da
  UF + 10 km) e `satelite_<uf>.pmtiles` (Google z0-16, opcional, tipo `satellite_uf`). Saiu `municipios_<uf>.sqlite`.
  Municípios por pasta (`<uf>/<município>/`, `areas_<uf>.json`) são legado: o código os suporta, fora da organização nova.
  O Worker v9 serve o que os manifestos declaram: sem mudança de comportamento.
- **App 2.8.0**: Padrão = `padrao_<uf>` (raster, lido do cabeçalho); endereços pelo banco da UF primeiro (depois raiz e
  áreas, legado); município por `addresses.municipality`.
- **Compatibilidade com o 2.7.0**: o mapa do Google vai com o tipo `basemap_uf` (mesma saída do `satellite_uf`): o 2.7.0 não conhece o tipo, ignora o arquivo e nunca tenta desenhar o raster como vetorial; fica sem mapa padrão (o `padrao_<uf>` OSM sai do manifesto) e sem o nome do município no carimbo (sem `municipios_<uf>`) até atualizar para o 2.8.0; baixa o `enderecos_<uf>`.
- **Estado**: publicação do 2.8.0 ainda não feita (depende de OK do usuário).

