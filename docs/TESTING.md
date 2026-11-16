# Testes

## Automatizados

| Onde | Comando | Cobre |
|---|---|---|
| Android | `cd android && ./gradlew test lint :app:assembleRelease` | (2.8.0: créditos juntando UF e municípios sem repetir, em `PackagesTest`; cabeçalho da Home só com versão e municípios, em `HomeHeaderTest`; saíram os testes do submenu de versão dos bancos e do `PmtilesInfo`) (2.7.0) fila de downloads na JVM (`DownloadQueueTest`: até 3 ao mesmo tempo, cancelar da fila, trabalho exclusivo segura a fila, aviso de 1 GB e "agora não"), mapa padrão e camada satélite opcional (`LayersTest`: manifesto de mapa, satélite fora do pendente sem pedido, satélite velho apagado, remover só o satélite, cabeçalho raster/vetorial), troca de chave (`KeyRotationTest`), chave estável das camadas e migração da escolha (`LayerKeysTest`, `GisRulesTest`), estilo com o padrão por baixo do satélite e padrão raster (`MapStyleTest`), aviso de posição antiga no carimbo (`StampTextTest`), linhas de mapa e satélite em Atualizações (`UpdatesModelTest`); UTM e geodésia (comparado com pyproj), leitura de coordenadas, manifesto assinado pelo pipeline aceito e adulterado rejeitado, manifesto atual com linhagem (`sources`) aceito e lido igual, fila de downloads e regra dos dados móveis (`DownloadsTest`), download parado sem Wi-Fi que retoma quando os dados móveis são liberados (`DownloaderHttpTest`), cabeçalho da Home sem região (`HomeHeaderTest`), tipo `satellite_detail` e data de geração do manifesto, cabeçalho e metadados PMTiles v3, texto do resultado de "Verificar atualizações", regra do endereço offline (`AddressRules`: lote do CNEFE, em cima da rua, zona rural, distância à linha), estilo do mapa (detalhe por cima do Sentinel-2, só rótulos sobre o satélite, rede no topo), aviso de versão da Home, codec de geometria, normalização da busca, ordem natural, rótulos de atributos, carimbo do sFoto (inclusive linha de endereço), EXIF ASCII, lixeira do sFoto (dias restantes, nome original), índice de mídia (poda, JSON corrompido, data de captura); lint sem erros; release com R8 |
| Pipeline | `cd pipeline && .venv/Scripts/python -m pytest -q tests` | (2.8.0) pacote da UF com mapa do Google e endereços (`test_checks.py`: mapa padrão raster ou vetorial aceito; `test_provenance.py`: mapa pela origem declarada nos metadados, `google-mapa`; `test_regions.py`: banco de endereços no pacote sem ruas do OSM, `municipio`/`cd_mun` em `area`, sem `municipios_`); `test_worldmap.py` e `test_raiz.py` apagados (o pacote da raiz foi descartado em 16/11) (2.7.0) conferência antes de assinar (`test_checks.py`: banco em `.partial`, rodada interrompida, banco vazio/corrompido/truncado/de outro esquema, PMTiles de tipo errado, fora da área, truncado ou falso, município não assinado, troca de chave), ingestão de PMTiles (`test_ingest.py`: filtro de mapa padrão e arquivo ilegível, detecção de UF/origem, recorte por municípios e proteção de zoom maior, recorte de estado pelo polígono IBGE, CLI `main()` nos modos `estado`/`ambos` e `--margem-estado`, sniff de tipo), ferramentas experimentais (`test_experimental.py`: faixa de tiles inclusiva, margem de 500 m, rodadas limitadas, recorte de zoom), chave estável das camadas, origem do satélite da UF pelos metadados; normalização, codec, rede em 3 sistemas de referência, clientes (ordem e mescla de duplicatas), assinatura, satélite detalhado no pacote com atribuição CBERS-4A, registro de fontes (`config/fontes.toml`) e linhagem no manifesto, manifesto do município mantido só sem mudança além da versão, padrão de nomes do Drive, banco de endereço (grafia de logradouros e rodovias, código de rodovia sem nome, um ponto por logradouro a cada ~25 m, esquema) |
| Worker | `cd server/worker && npm ci && npm test` | (v9, sem mudança no 2.8.0) `/catalog` só com o que o manifesto declara; token renovado em 401 (sem laço), 404 do Drive como 404, cota/limite de taxa como 503 com `Retry-After`, tempo limite (504), listagem paginada, um pedido de token por isolate frio; ETag/304, canal de teste, transporte gzip, `/tiles`; rotas abertas sem ativação, `/catalog` completo, catálogo em 2 listagens do Drive, `force` limitado, cache no KV entre isolates, ID novo relido antes de 404, download só de arquivos dos manifestos (com Range), rotas antigas do v4 recusadas |

O CI (`.github/workflows/ci.yml`) roda os três a cada push/PR e em tags `app-v*`/`worker-*`: Android com
`assembleRelease` sem assinatura, Worker com `npm ci` e empacotamento por `wrangler deploy --dry-run`, pipeline com
`pyflakes`. O repositório ainda não tem remote: o CI roda no primeiro push.

Contagem em 16/11/2026: Android 143 testes JVM (variante debug), pipeline 119, Worker 43 — todos passando; lint sem
erros. (O 2.7.0 tinha 143, 133 e 43; antes do descarte do pacote da raiz, o mesmo dia chegou a 144 e 126.)

### Roteiro do 2.8.0 no A23 (a fazer após a publicação)

1. Instalar por cima do 2.7.0: Atualizações traz o `padrao_<uf>` (mapa do Google) e o `enderecos_<uf>.sqlite` da UF.
2. sGis: abre no Padrão com o mapa do Google (nomes das ruas dele); Satélite mescla com o padrão sem rótulos por cima;
   Configurações só com Mapas e Elementos GPKG.
3. sFoto: carimbo offline com rua, bairro e município vindos do banco da UF, sem `municipios_<uf>`.
4. Home: "App x" e municípios baixados, sem tamanho; Configurações → Sobre sem "Dados da região" e com o crédito
   "Mapa © Google" em "Fontes dos dados".

### Roteiro do 2.7.0 no A23

1. Instalar por cima do 2.6.0: as camadas desligadas no sGis continuam desligadas (migração da escolha pela chave).
2. Atualizações: "Mapa padrão (mundo)" aparece em "Disponível para baixar" quando publicado; baixar dados de uma região
   traz o mapa junto. Cada região instalada mostra "Camada satélite (opcional)" com Baixar/Remover.
3. sGis: abre no Padrão; com a camada satélite baixada, Satélite mostra a imagem por cima do padrão (o padrão aparece
   fora da área da imagem) e os nomes das ruas por cima; fechar e abrir o app volta ao Padrão.
4. sFoto: GPS sem sinal por mais de 30 s mostra "GPS: última posição há …" no carimbo; app em segundo plano para o GPS.
5. Leitor de tela (TalkBack): obturador "Tirar foto", flash com o modo atual, linhas de ajuste como chave/caixa.

## Validação no aparelho (Galaxy A23, Android 14, 09/11/2026)

Pacote RO (1,88 mi elementos de rede, 89.071 UCs) instalado por adb no app debug.

| Verificação | Resultado |
|---|---|
| Manifesto assinado verificado e região carregada | ✅ "Pronto offline", versão 2026.11.10 |
| sGis: mapa padrão offline (PMTiles + fontes locais), rótulos, subestações | ✅ |
| sGis: rede no zoom de rua (MT, BT, postes, trafos, chaves) e UCs | ✅ |
| sGis: identificar transformador (atributos legíveis), UC, poste | ✅ |
| sGis: busca por prefixo de código ("cfca600") e voo até o resultado | ✅ |
| sGis: painel de posicionamento | ✅ ±4,4 m H / ±4,3 m V, 21 de 40 satélites |
| sGis (10/11): ícones e cores do sGis original, sem UCs no mapa, barra de escala | ✅ |
| sGis (10/11): Camadas → abas Mapas (Padrão/Satélite) e Elementos GPKG (marcar/desmarcar) | ✅ |
| sGis (10/11): elemento mostra só dados do banco + Copiar info + Ir até | ✅ chave CACFU02181 |
| sGis (10/11): toque longo mostra UTM uma única vez | ✅ |
| sFoto (10/11, porte do original): carimbo com ícones, cor e posição, EXIF | ✅ |
| sFoto (10/11): foto em resolução máxima com carimbo | ✅ 3060×4080, EXIF com GPS/altitude/direção; carimbo idêntico ao da prévia |
| sFoto (10/11): barras mais finas, obturador menor, carimbo inteiro na prévia | ✅ |
| sFoto (10/11): galeria desliza entre fotos | ✅ "1 / 72" → "2 / 72" |
| sGis (10/11): Configurações (Mapas + Elementos GPKG), marcar/desmarcar camada | ✅ |
| sFoto (10/11): vídeo com carimbo | ✅ 720×1280, 8 s; **sem áudio** porque o microfone nunca tinha sido pedido (corrigido: agora pede) |
| sFoto (10/11): vídeo com áudio | ✅ após o usuário liberar o microfone |
| sFoto (10/11): vídeo em 4:3 com carimbo inteiro | ✅ 1080×1440; antes 720×1280 recortado do quadro 3:4 (carimbo e logo cortados, aspecto de zoom) |
| sFoto (10/11): celular deitado — ícones giram, carimbo acompanha | ✅ foto 4080×3060 e vídeo com rotação -90° no arquivo, carimbo em pé no canto inferior direito |
| sFoto (10/11): foco por toque | ✅ anel no ponto; câmera confirmou o foco |
| sGis (10/11): Configurações abrem com as seções recolhidas | ✅ |
| sFoto (10/11): galeria — selecionar vários (tocar e segurar) e compartilhar | ✅ menu do Android com "2 imagens" (nada enviado) |
| sFoto (10/11): Lixeira — mover, restaurar, excluir de vez, esvaziar, mover pelo visualizador | ✅ Android 13 (A23): arquivos `.trashed-…` do sistema, restaurado com nome e data originais; testado só com fotos tiradas para o teste |
| sFoto: Lixeira no Android 8–10 (pasta interna) | ⬜ sem aparelho para testar |
| sFoto (10/11, revisão): disparar e voltar na hora | ✅ antes a câmera desligava e o CameraX abortava a captura; agora a saída espera o quadro e a foto (3060×4080) é salva com metadados |
| sFoto (10/11, revisão): gravar vídeo e sair pelo voltar | ✅ vídeo 1080×1440 com "Dados do overlay" guardados |
| sFoto (10/11, revisão): endereço sem Wi-Fi / com Wi-Fi | ✅ sem Wi-Fi "Cacoal-RO" (pacote RO); Wi-Fi religado → rua e bairro voltam sozinhos |
| sFoto (10/11, revisão): miniatura e galeria após capturas | ✅ miniatura é a captura nova; galeria por data de captura; índice mantido |

Problemas encontrados no aparelho e corrigidos (10/11, porte do sFoto): foto em 1440×1080 — no A23 (câmera nível
LIMITED) o CameraX só usa 4080×3060 com `CAPTURE_MODE_MAXIMIZE_QUALITY` + `PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE`,
e o efeito de carimbo na captura também puxa a foto para o fluxo da prévia (agora o carimbo é desenhado na foto);
microfone nunca pedido porque o pedido só disparava se faltasse câmera ou localização.

Problemas encontrados no aparelho e corrigidos (10/11): registro coletado invisível com a camada "Meus registros"
desligada (agora religa ao salvar); "Voltar" fechava o sGis com painel aberto; contador do rastro zerava após
reinício (agora vem do banco); texto do carimbo cortado ao lado do mini mapa (agora a letra reduz até 70%);
seletor de fotos remove a localização do EXIF (agora pergunta); cópia carimbada com nome repetido.

Problemas encontrados no aparelho e corrigidos: SQLite do sistema sem R*Tree (agora SQLite embutido); UCs
duplicadas na base (mescladas no pipeline); foto em 1440×1080 (agora resolução máxima); toque pegando o poste em
vez do transformador; texto EXIF com `?`; elemento selecionado escondido atrás do painel.

## Versão 2.6.0 — fila de downloads, dados móveis e Home sem região (14/11/2026, A23)

`./gradlew test lint :app:assembleDebug :app:assembleRelease` verde (135 testes JVM, lint sem erros). No A23 (app
debug ao lado do 2.5.0 de produção, Worker de produção, só leitura):

| Teste | Resultado |
|---|---|
| Home: "App 2.6.0-debug · sem dados baixados", sem estado embaixo do "sHub" | ✅ |
| Atualizações: rede no subtítulo ("Wi-Fi"), "Disponível para baixar" | ✅ |
| Baixar a base de RO (763 MB) pela fila, com o serviço em primeiro plano e a notificação de progresso | ✅ |
| "Adicionar municípios (15 disponíveis)" depois da base | ✅ |
| Seletor, 3 downloads ao mesmo tempo, tela bloqueada, aviso de dados móveis acima de 1 GB | ⏳ celular em uso pelo usuário durante o teste |

## Versão 2.5.0 — Home hub, Atualizações estilo loja, atualização automática (13/11/2026, emulador)

Validado no emulador Pixel 6 / Android 14 (`C:\dev\android_emulator`, app debug), contra o Worker de PRODUÇÃO
(somente leitura; nada publicado):

| Teste | Resultado |
|---|---|
| Home: engrenagem, "Ferramentas", linha de Atualizações sem região ("Dados da região disponíveis para baixar") | ✅ |
| Configurações: Atualizações, Armazenamento (0 MB / 2,26 GB livre), Sobre; 7 toques na versão → modo de testes e Canal de teste; desligar | ✅ |
| Atualizações: resumo, "Disponível para baixar", permissão de notificações pedida no primeiro acesso | ✅ |
| Baixar RO pela tela nova: 5 arquivos (763 MB), conferidos e instalados — "Rondônia atualizado (versão 2026.11.12.1940)" | ✅ |
| Baixar município (Cacoal, 101 MB) pela tela nova; vai para "No aparelho" com Remover | ✅ |
| WorkManager: trabalho agendado no JobScheduler; rodada executada → `Worker result SUCCESS` | ✅ |
| sGis: busca por coordenada, município (Cacoal - RO), modo Satélite com o CBERS-4A de Cacoal baixado, rede por cima | ✅ |
| Testes JVM: downloader contra servidor HTTP real (9), UserMessages, UpdatesModel, GisRules, Worker v8 (24), pipeline (24) | ✅ |

Falta no A23 (depois de publicar no canal de teste): atualização 2.4.1 → 2.5.0 pelo Drive; gzip de verdade (o Drive
ainda não tem os `.gz`); 304 do catálogo (Worker v8 não publicado); Remover e Atualizar tudo; notificação da
atualização automática com o celular carregando.

## Versão 2.4.0 — municípios escolhidos pelo usuário (roteiro)

Satélite detalhado (CBERS-4A 2 m) e endereços passam a vir **por município** (áreas: `<uf>/<slug>/` no Drive, manifesto
`manifest_<uf>_<slug>.json` assinado com a mesma chave). O pacote base da região não traz mais `enderecos_<uf>` nem
`detalhe_<uf>` (o app ainda aceita os dois, se vierem). No aparelho: `files/regions/<uf>/areas/<slug>/`.

Automatizados verdes: 82 testes Android (novos: `AreasTest` com manifesto de área, nomes/slug inseguros recusados,
instalar/atualizar/remover área, limpeza do base preservando `areas/`, escolha do banco de endereços por código IBGE;
`UpdateSummaryTest` com municípios; `MapStyleTest` com um detalhe por município); lint sem erros; debug e release
2.4.0 (20400) compilados. Teste no A23 **pela atualização vinda do Drive** (sem adb install):

| Verificação | Estado |
|---|---|
| 2.3.1 → Home "Há arquivos mais recentes: app 2.4.0 e dados …" → Baixar atualização → instalador do Android | ⬜ |
| Atualizações: seção "Municípios — Rondônia" com nome, tamanho e "Não baixado"; busca aparece com mais de 8 municípios | ⬜ |
| Baixar Cacoal: progresso "Cacoal — Arquivo 1 de 2: Satélite detalhado — …"; sem Wi-Fi pausa e continua | ⬜ |
| sGis em Satélite: Cacoal em 2 m por cima do Sentinel-2; fora de Cacoal, Sentinel-2; com 2 municípios, os dois aparecem | ⬜ |
| Configurações do sGis → Dados da região → Municípios baixados: versão, tamanho, zoom e fonte de cada arquivo | ⬜ |
| sFoto em Cacoal, **Wi-Fi desligado**: rua e bairro do `enderecos_ro_cacoal.sqlite`; em município não baixado só "Cidade-UF" | ⬜ |
| Remover Cacoal (confirmação) → some do sGis e do sFoto; o pacote base continua | ⬜ |
| Nova versão de Cacoal no Drive → "Verificar atualizações" avisa "Cacoal mais recente…"; município não baixado nunca aparece como atualização; "Baixar atualização" atualiza base e municípios baixados | ⬜ |

## Versão 2.3.1 — endereço offline, atualização pelo Drive no A23 (12/11/2026)

Automatizados verdes (60 testes Android, 9 do pipeline, 10 do Worker). Tudo instalado pelo próprio app, sem adb.

| Verificação | Estado |
|---|---|
| 2.2.2 → "Há arquivos mais recentes: app 2.3.0" (o 2.2.x ignora o tipo `addresses`); APK baixado do Drive pelo Worker e instalado pelo instalador do Android | ✅ |
| 2.3.0 → "app 2.3.1 e dados 2026.11.12.1056" com "54,1 MB a baixar" (só `enderecos_ro.sqlite`); dados e app atualizados pelo app | ✅ |
| Home: "App 2.3.1 · Dados 2026.11.12.1056", atribuição do IBGE | ✅ |
| sFoto no Wi-Fi: "Avenida Dois de Junho - Jardim Clodoaldo - Cacoal-RO" | ✅ endereço completo |
| sFoto **sem Wi-Fi** (só o banco offline): rua e bairro em área urbana; zona rural só "Cidade-UF" ou a rua com dado perto | ⬜ falta testar em campo/Wi-Fi desligado (no Wi-Fi não dá para saber se a rua veio do banco ou do Geocoder) |

## Versão 2.2.1 — validação no A23 (12/11/2026)

Correções da revisão de código do 2.2.0. Automatizados verdes (54 testes Android, 6 do pipeline, 10 do Worker v6;
lint sem erros; debug e release compilados). Pipeline: 8 testes (inclui o padrão de nomes do Drive).

| Verificação | Estado |
|---|---|
| Release 2.2.1 por cima do 2.2.0: dados mantidos; Home "Em dia" usando o Worker v5 (sem `/catalog`, cai para as rotas antigas) | ✅ |
| Desempenho (partida, memória, arrasto no sGis) | ✅ medido; ver [PERFORMANCE.md](PERFORMANCE.md) |
| Verificação pelo `/catalog` (Worker v6 05703daf): resultado "Tudo em dia" na própria Home em menos de 4 s | ✅ |
| APK 2.2.1 publicado no Drive (mesmo link; MD5 conferido) e servido pelo Worker | ✅ |

## Versão 2.2.0 — validação no A23 (11/11/2026)

Automatizados verdes (52 testes Android, 6 do pipeline, 7 do Worker; lint sem erros; debug e release compilados).
Worker v5 publicado (versão 4e02dc02).

| Verificação | Estado |
|---|---|
| Release 2.2.0 instalado por cima do 2.1.0: dados mantidos, sGis abre com o satélite de Cacoal | ✅ |
| Home sem ativação: verificação automática no Wi-Fi e botão "Verificar atualizações" → "Em dia · verificado em …" | ✅ |
| Arquivos mais recentes que os instalados (debug com dados 2026.11.10.0152 e versionCode abaixo do publicado): aviso "Há arquivos mais recentes que os seus: app 2.1.0 e dados 2026.11.10.2100" com **Baixar atualização** | ✅ |
| Baixar atualização sem ativação: dados da região atualizados; APK baixado e conferido (não instalado) | ✅ |
| Tempo da verificação: releitura forçada do Drive ~3,4 s; consultas seguintes ~0,2 s | ✅ |

## Versão 2.1.0 — validação no A23 (10/11/2026)

Automatizados verdes em 10/11/2026 (58 testes Android, 6 do pipeline, 11 do Worker; lint sem erros; debug e release
compilados). Depende do aparelho:

| Verificação | Estado |
|---|---|
| Satélite detalhado de Cacoal por cima do Sentinel-2; fora de Cacoal e abaixo do z12 aparece o Sentinel-2; z17+ amplia o z16 | ✅ release 2.1.0, centro de Cacoal |
| Nomes das ruas legíveis sobre o satélite; rede elétrica por cima | ✅ (com rede densa, os rótulos da rede têm prioridade e os nomes das ruas aparecem ao aproximar); desligar o ajuste: ⬜ |
| Configurações → Região (uma região: aparece selecionada) e Dados da região (submenus com versão, zoom, descrição) | ✅ |
| Home: "App 2.1.0 · Dados …"; aviso de dados com mais de 30 dias | ✅ versões; aviso de 30 dias ⬜ (dados novos) |
| APK de release 2.1.0 instalado no A23 (pacote com.saile.shub, ao lado do debug) | ✅ |

## Ainda não validado

- Instalar pelo próprio app uma versão nova publicada no Drive (o download e a conferência do APK foram validados;
  a instalação depende de publicar uma versão maior que a instalada).
- Uso real em campo (sol forte, luvas) e consumo de bateria.
