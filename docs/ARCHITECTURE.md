# Arquitetura

## Módulos Android

```text
:app                 Application (DI manual), MainActivity, navegação, BuildConfig a partir do .env
:feature:home        hub: prontidão offline, atalhos das ferramentas
:feature:sync        SyncManager (orquestra) + DownloadQueue (fila, testada na JVM) + PackageRows (linhas),
                     SyncService (foreground dataSync), UpdatesModel (tela no padrão de loja)
:feature:gis         sGis (MapLibre 12.3, estilo gerado em runtime, ícones SVG do sGis original)
:feature:camera      sFoto: CameraScreen (câmera e prévia), CameraCapture (estado e captura), CameraFeed
                     (sensores do carimbo, presos ao ciclo de vida), CameraControls (barras); galeria
:data:device         HTTP (Wi-Fi; dados móveis no que o usuário pede), GPS e bússola
:data:packages       manifestos assinados (região, município, mapa), download com retomada, leitores dos bancos
:core:geo            UTM/SIRGAS 2000, geodésia, leitura de coordenadas (JVM puro, testado)
:core:common         formatação pt-BR (JVM puro)
:core:designsystem   tema escuro de alto contraste, componentes com área de toque de luva (56 dp)
```

Regras: `feature` não depende de outra `feature`; o `:app` liga tudo. DI manual em `AppContainer` (grafo pequeno,
sem reflexão). Convention plugins em `android/build-logic`. Textos das telas em `res/values/strings.xml` de cada
módulo (os de funções puras testadas na JVM ficam no código); GPS e sensores das telas só com a tela visível
(`repeatOnLifecycle(STARTED)`); pilha de telas salva (`Navigator.Saver`).

## Pacote de região

Gerado no PC por `pipeline/build_region.py`. O celular nunca processa dados brutos. **Nada é assinado sem
conferência** (`shub_pipeline/checks.py`): bancos gravados em `.partial` e trocados só depois do `quick_check`;
antes de assinar, tabelas e contagens mínimas de cada banco e, em cada PMTiles, cabeçalho v3, tipo de tile da camada,
zooms, limites cruzando a área do pacote e arquivo não truncado.

| Arquivo | Conteúdo | Índices |
|---|---|---|
| `rede_<uf>.sqlite` | camadas e elementos; geometria em formato binário próprio; atributos em array alinhado a `layer.columns` | R*Tree por camada (`rtree_<id>`), FTS4 sem conteúdo |
| `clientes_<uf>.sqlite` | UCs (1 por UC/rota), com livro e rota como atributos | FTS4; cdc; medidor; (lon, lat) |
| `enderecos_<uf>.sqlite` | banco de endereços (CNEFE 2022 do IBGE): rua, bairro, urbano/rural e município por setor censitário; carimbo do sFoto e popup do sGis | R*Tree |
| `padrao_<uf>.pmtiles` | mapa padrão: Google, camada "mapa", raster WebP z0-16, polígono da UF + 10 km com recorte no pixel (até o 2.7 era OSM vetorial) | — |
| `satelite_<uf>.pmtiles` | camada satélite da UF, **opcional** (tipo `satellite_uf`, só baixa se o usuário pedir; apps < 2.7.0 ignoram), Google z0-16, polígono da UF + 10 km, recorte no pixel com alfa (gerada no `s_Mosaic_Sat` por `tools/google_tiles.py`); origem declarada nos metadados (Sentinel-2, Google, Esri…) | — |
| `manifest_<uf>.json` + `.sig` | nome, versão, limites, SHA-256 e tamanho de cada arquivo | assinatura ECDSA P-256 |

Organização do 2.8.0 (decisão de 16/11/2026): tudo por UF; a raiz do Drive só tem o APK. Um pacote da raiz com mapa e
endereços (`build_raiz.py`) foi feito e descartado no mesmo dia; o app ainda lê um `mapa_manifest.json` da raiz se
existir (compatível com o 2.7.0), mas o pipeline não gera mais. Saiu do pacote da UF o `municipios_<uf>.sqlite`
(`LEGACY_KINDS`; o município vem do banco de endereços). `build_region.py` não recorta mais o Protomaps (`basemap.py` e
`worldmap.py` apagados), copia o `padrao_<uf>`/`satelite_<uf>` das fontes e gera o banco de endereços direto no pacote
(sem ruas do OSM: tabela `via` vazia, a rua vem do ponto do CNEFE mais próximo; `municipio`/`cd_mun` na tabela `area`,
meta `enderecos_schema=2`). A malha do IBGE só serve de geometria de cobertura/corte: nunca é entregue nem creditada.
Desde 16/11/2026 (decisão do operador) o pacote da UF é publicado em `<uf>/fontes/` (`.data/packages/<uf>/` no PC); o
Worker 9.1 lê o manifesto de lá (sem ele, de `<uf>/`, como até o 2.7.0) e só entrega o que o manifesto declara, então
entradas brutas guardadas na mesma pasta nunca chegam ao celular.

### Pacotes por município (2.4.0)

Gerados por `pipeline/build_area.py`, publicados em `<uf>/<município>/` e baixados só pelos municípios que o usuário
escolhe (Atualizações → Municípios). O Worker (desde o v7) lista cada um em `areas` de `/catalog` e `/regions/<uf>`, lendo o índice `<uf>/areas_<uf>.json`
(gravado pelo pipeline; uma leitura por UF); o app guarda
em `files/regions/<uf>/areas/<município>/` com a mesma troca atômica do pacote base (manifesto por último).

| Arquivo | Conteúdo | Índices |
|---|---|---|
| `satelite-cbers4a_<uf>_<município>_z12-16.pmtiles` | mosaico CBERS-4A 2 m do município inteiro (sMosaic), WebP | — |
| `enderecos_<uf>_<município>.sqlite` | recorte do banco de endereços da UF pelo limite do município (+~110 m) | R*Tree |
| `manifest_<uf>_<município>.json` + `.sig` | como o da região, com `area` (slug) e `code` (IBGE); mesma chave | assinatura ECDSA P-256 |

Contratos compartilhados entre Python e Kotlin (cobertos por testes dos dois lados):
- **Geometria**: `u16 nParts`; por parte `u32 nPoints` + pontos `(i32 lon×1e6, i32 lat×1e6)`, little-endian.
- **Busca**: NFKD, sem acentos, minúsculas, `[^0-9a-z]+` → espaço; consulta FTS = termos com `*`.
- **Manifesto**: JSON canônico (`sort_keys`, separadores `,` `:`); assinatura DER em Base64. O app aceita uma ou mais
  chaves públicas (`config/manifest_public_key.txt`, uma por linha): troca de chave sem deixar a frota órfã.
- **Camadas da rede**: `layer.key` estável (o kind; repetido → kind-2, kind-3… na ordem do nome da tabela); o app
  guarda as camadas desligadas por ela e calcula a mesma chave em bancos antigos (`LayerKeys`).
- **PMTiles**: tipo de tile no byte 99 do cabeçalho v3 (pipeline confere; app escolhe raster ou vetorial).

### Por que SQLite embutido

O SQLite do Android varia por fabricante. No Galaxy A23 ele **não tem o módulo R*Tree**, e a primeira versão do sGis
caiu ao abrir o mapa. Os bancos da região são abertos com `androidx.sqlite:sqlite-bundled` (SQLite 3.46 com R*Tree
e FTS3/4/5, ~1,9 MB por ABI): mesmo comportamento em qualquer aparelho.

### Duplicatas na base de clientes

A origem repete cada UC por ciclo de coleta (175.430 registros para 89.071 UCs), com coordenadas diferentes
(média ~500 m de diferença). O pipeline mantém 1 por (livro, rota, CDC): a coordenada de **melhor precisão** e a
**menor conta** (posição mais cedo na sequência).

## Sincronização

1. `GET /regions/<uf>` → manifesto (bytes exatos em Base64) + assinatura + links. O app verifica a assinatura com a chave embutida.
2. Compara o SHA-256 de cada arquivo com o instalado → lista do que baixar.
3. Baixa **todos** para `.partial/` (HTTP Range, retoma do mesmo byte; sem rede permitida pausa e espera) e confere o SHA-256.
4. Só então renomeia todos para o lugar e grava o manifesto **por último**. Uma interrupção nunca deixa a região meio trocada.
5. `OfflineData.reload()` reabre os bancos; os antigos são fechados depois que o novo estado é publicado.

Sem ativação desde o 2.2.0 / Worker v5 (fase de testes): as rotas de leitura do Worker são abertas e o app não assina
as requisições. "Verificar atualizações" (Home e Atualizações) faz um pedido só, `/catalog?force=1` (Worker v9 no ar:
regiões, municípios, app; ETag/304; Worker antigo sem `/catalog` cai para `/regions` + `/regions/<uf>`
+ `/app`); se o
servidor tiver versão mais nova que a instalada, a Home mostra o aviso com **Baixar atualização**, que já inicia o
download dos dados da região ativa (ou do APK) e abre Atualizações com o progresso. A importação por pasta do 2.1 foi
removida: dados só chegam pelo download.

O tráfego sai pela rede Wi-Fi **sem cobrança** (`NET_CAPABILITY_NOT_METERED`) ou, nos downloads que o usuário pediu,
pelos dados móveis (`NetAccess`, UPDATES.md §8), sempre via `Network.openConnection` na rede escolhida.
A verificação e a atualização automáticas nunca usam dados móveis; hotspot e qualquer rede com cobrança contam
como dados móveis. Downloads longos rodam no `SyncService` (foreground `dataSync`), na fila da `DownloadQueue` (até 3
ao mesmo tempo, cada pacote com a sua liberação de dados móveis).

A atualização do app usa o mesmo caminho (manifesto assinado + SHA-256). Quem instala é o instalador do Android,
que ainda exige a mesma assinatura de release.

## sGis

- Estilo MapLibre montado em Kotlin (`MapStyle`): `pmtiles://file://…` para o mapa padrão e o satélite, fontes Noto Sans
  nos assets (OFL), camadas do sHub como fontes GeoJSON vazias.
- Camada Padrão: `padrao_<uf>` (mapa do Google, raster, com os nomes das ruas do próprio Google; `BaseMap` lê o tipo de
  tile do cabeçalho, `ActiveRegion.basemapRaster`); sem ele, o mapa da raiz (legado). Ao abrir o app o sGis começa no Padrão.
- Satélite (2.7.0: **mescla** com o Padrão): mapa padrão por baixo (aparece onde não há imagem) →
  satélite da UF (`sat`) → um detalhe por município baixado (`satdet`, `satdet1`…) → rótulos vetoriais só de um
  `padrao_<uf>` vetorial antigo (o ajuste "Nomes das ruas no satélite" foi removido no 2.8.0; com o pacote novo
  não há rótulos sobre o satélite) → rede elétrica e seleção. O `pmtiles_file_source` do MapLibre
  12.3 monta o TileJSON com bounds/minzoom/maxzoom do cabeçalho e responde "sem conteúdo" fora deles, por isso o
  estilo não declara esses campos. `PmtilesHeader` lê o mesmo cabeçalho só para mostrar zoom e descrição nas
  Configurações.
- Ao parar a câmera, consulta só a área visível (+15%) das camadas habilitadas cujo zoom mínimo foi atingido
  (até 6.000 por camada) e gera GeoJSON em texto (sem `String.format`).
- Toque: elemento pontual mais próximo do dedo; poste e UC perdem para equipamento no mesmo lugar.
- Busca única: coordenada (UTM, decimal, GMS), UC/medidor/cliente e código de ativo, tudo por FTS.

## sFoto

Porte fiel do sFoto original. `StampText` (textos, função pura testada) e `StampPainter` (desenho proporcional ao menor
lado do quadro) produzem o carimbo da prévia, da foto e do vídeo.

- Prévia e vídeo: CameraX `OverlayEffect` desenha o carimbo em cada quadro; vídeo em 4:3, com áudio.
- Foto: capturada em memória na resolução máxima (`MAXIMIZE_QUALITY` + `PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE`;
  sem isso o A23 entregava 1440×1080; agora 3060×4080), carimbada com o mesmo `StampPainter` e gravada em
  `Pictures/sHub` com EXIF (data, GPS, altitude, direção magnética, operador, endereço).
- Tela travada em retrato; a posição do aparelho (`DeviceOrientation`) gira os ícones e o carimbo e define a rotação
  da foto e do vídeo. Foco e exposição por toque.
- Endereço offline primeiro (`AddressResolver`): o `:app` passa um `PlaceLookup` (a câmera não depende de
  `:data:packages`) que junta `MunicipalityDb` (município/UF e código IBGE) e o `AddressDb` do município baixado com esse código
  (`enderecos_<uf>_<município>.sqlite`: rua, bairro,
  urbano/rural; regra pura em `AddressRules`). O Geocoder só completa o que faltar no Wi-Fi sem cobrança
  (`UnmeteredWifi`) e nunca na zona rural. Uma consulta por vez; resultado de um ponto já deixado para trás é descartado.
- Salvamento em `CaptureSaver` (escopo do processo): sair da tela não cancela foto/vídeo em gravação; a saída espera
  o quadro da foto chegar, porque desligar a câmera antes aborta a captura no CameraX.
- `sfoto_media.json` (dados da captura) e o índice da lixeira (Android 8–10) gravados com `AtomicFile`; arquivo
  ilegível vira `*.corrompido` em vez de ser sobrescrito vazio. Ao abrir a galeria, entradas de mídias que o sistema
  já apagou são podadas (só se as consultas ao MediaStore deram certo). Galeria ordenada por `DATE_TAKEN`.
