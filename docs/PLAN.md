# sHub — Plano de engenharia (v2, do zero)

## Produto

Hub de ferramentas de campo para eletricistas, **100% offline**; dados e app atualizados no Wi-Fi (o que o usuário pede também por dados móveis, com aviso acima de 1 GB).

| Ferramenta | O que é | Referência funcional |
|---|---|---|
| **sGis** | Localizar elementos da rede elétrica e clientes: mapa padrão/satélite offline, elementos GPKG com ícones, busca (ativo, UC, medidor, cliente, coordenada), informações do banco, copiar e rota no Google Maps. | sGis original (estilo e ícones) |
| **sFoto** | Câmera técnica com carimbo na foto e no vídeo: UTM, GEO, altitude, azimute, data/hora, endereço, nome, logo; galeria própria. | sFoto original (porte fiel) |

Nenhum código de terceiros descompilado é usado. Tudo é escrito do zero.

## Fase atual: laboratório regional (decisão de 12/11/2026)

- O sHub está em **laboratório e teste regional**: o objetivo é colher o retorno dos eletricistas sobre o que
  melhorar. Só **Rondônia** é trabalhada nesta fase; as outras UFs têm pasta no Drive com o padrão pronto, sem dados.
- **Tudo fica no Google Drive** (`energisa-data`), servido pelo Worker. Não migrar para outro armazenamento (R2, S3,
  servidor próprio) nesta fase. Os limites conhecidos (cota de download do Drive, catálogo único, plano gratuito da
  Cloudflare) não pesam com a equipe de testes; ver `docs/PERFORMANCE.md`.
- Depois de meses de teste e consolidação, se o app for adotado oficialmente pela empresa, **a origem dos dados e a
  forma de entrega vão mudar** (sistemas e infraestrutura da distribuidora, controle de acesso, distribuição
  gerenciada). Por isso o foco agora é manter **tudo padronizado**: nomes e layout do Drive, manifestos assinados,
  esquemas dos bancos e contratos Python ↔ Kotlin. Assim a troca futura é só de origem e de transporte, sem mudar o
  app nem o formato dos pacotes.
- Adiado para a fase oficial: armazenamento de objetos, limite de requisições e controle de acesso por aparelho
  (o catálogo com ETag/304 e cache no KV já existe desde o Worker v8).
- **Crescimento por configuração (13/11/2026):** as regiões estão em `config/regioes.toml` e `pipeline/build_uf.py`
  gera uma UF do zero a partir dele (OPERATIONS.md §1.3). Primeiro uso: **MT só com Comodoro e Rondolândia**
  (municípios da divisa pedidos pelo usuário): municípios + mapa padrão no pacote base, endereços por município, sem
  rede/clientes/satélite. Gerado localmente; publicação aguardando o OK do usuário.
- **Registro de fontes e linhagem (14/11/2026):** passo 1 da proposta de estrutura de dados. `config/fontes.toml`
  registra as fontes, e cada arquivo do manifesto leva os ids das suas fontes em `sources` (UPDATES.md §7,
  OPERATIONS.md §1.4). Só registra: licença e conferência são campos, sem regra aplicada. Os apps instalados ignoram
  o campo.
- **App 2.6.0 (14/11/2026, a publicar):** Atualizações curta com seletor de municípios (busca e caixas de marcar), até
  3 downloads ao mesmo tempo também com a tela bloqueada, dados móveis no download pedido (aviso acima de 1 GB) e Home
  sem região nem estado (UPDATES.md §8). Pedido do usuário.

- **App 2.8.0 (16/11/2026, a publicar; decisão do usuário):** tudo por UF; a raiz do Drive só tem o APK. Pacote da UF com
  `rede_`, `clientes_`, `enderecos_<uf>.sqlite` (CNEFE/IBGE com município por setor), `padrao_<uf>.pmtiles` (agora o mapa do
  Google, raster z0-16, polígono + 10 km, no lugar do OSM) e `satelite_<uf>.pmtiles` (Google, opcional); sai o
  `municipios_<uf>`; nada do OpenStreetMap. Municípios por pasta viram legado. Um pacote da raiz com mapa e endereços
  (`build_raiz.py`) foi feito e descartado no mesmo dia. No app: Padrão = `padrao_<uf>`, Configurações do sGis só com Mapas e
  Elementos GPKG, Home sem o tamanho dos dados, créditos em Sobre. Worker v9 sem mudança. Publicação depende de OK do
  usuário.

- **App 2.7.0 (15/11/2026, a publicar), avaliação P1/P2 e camadas novas (pedido do usuário):** mapa padrão mundial
  na raiz do Drive (`mapa_mundi_osm.pmtiles`, `build_mundi.py`, Worker v9; trocado no 2.8.0) como camada Padrão em qualquer região; camada
  satélite da UF opcional (`satelite_<uf>.pmtiles`, só quem pede baixa) mesclada com o padrão no sGis; ao abrir o app o
  sGis começa no Padrão. Junto: conferência antes de assinar, camadas da rede por chave estável, idade da posição no
  carimbo, Worker resiliente (401/tempo limite/paginação/404), ferramentas experimentais com rodadas limitadas, CI com
  release e lockfile, tags de versão, SyncManager e câmera divididos, sensores presos ao ciclo de vida, strings.xml e
  acessibilidade, app aceitando duas chaves, roteiros de incidente (RUNBOOKS.md). Os P0 da avaliação (acesso aos
  dados, `/tiles`, bugs da fila, remote do git, origem do ingest) ficam para decidir com o usuário.

- **Travas de origem retiradas pelo usuário para testes (13/11/2026):** o usuário decidiu retirar, por conta própria,
  a verificação de origem/licença das imagens de satélite (`SATELLITE_ORIGINS` em `pipeline/shub_pipeline/areas.py`,
  usada em `pipeline/build_area.py` e `pipeline/ingest.py`), para testes de qualidade e validação da base de dados. Com
  isso o pipeline passa a empacotar e publicar imagem de qualquer origem, inclusive sem licença conferida para uso
  offline nos celulares (ex.: mosaicos do Google Maps). A alteração é feita pelo usuário; o assistente não a fez. Em
  15/11/2026 o operador autorizou expressamente os recortes Google/Esri para uso operacional interno (CLAUDE.md). Ver
  SECURITY.md ("Pendências conhecidas") para o que precisa ser revisto antes de qualquer uso oficial.

## Princípios

1. **O servidor prepara, o celular só consome.** Pacotes por região já indexados; o celular baixa, confere e troca o arquivo.
2. **Offline por padrão.** Nenhuma tela depende de rede. Atualização automática só no Wi-Fi sem cobrança; o download que o usuário pede pode usar dados móveis (aviso acima de 1 GB). Se a conexão cair, pausa e continua do mesmo byte.
3. **Integridade ponta a ponta.** Manifesto assinado (ECDSA P-256/SHA-256) com SHA-256 de cada arquivo; chaves públicas embutidas no app (uma ou mais, para a troca de chave). Nada é assinado sem conferência no pipeline.
4. **Sem login.** Até o 2.1.0, convite de uso único + chave EC no Keystore; desde o 2.2.0 (fase de testes) sem ativação: quem tem o APK baixa os dados.
5. **Telas pequenas, lógica testável.** Fluxo de estado unidirecional; MapLibre só dentro de `:feature:gis`.
6. **Medido, não suposto.** Metas de desempenho verificadas no celular real.

## Arquitetura

```text
pipeline/ (Python, PC)                 server/worker (Cloudflare, v9)      android/ (Kotlin)
 fontes: GPKG rede, JSON clientes,      /catalog (manifestos assinados:     :app
         PMTiles do mapa/satélite, ──▶   regiões, mapa, endereços, app) ──▶ :feature:home  :feature:gis
         IBGE (CNEFE, setores)          /download/:id (Range)               :feature:camera
 saída por região (ex. RO):             cache 60 s + KV 5 min, ETag/304     :feature:sync
   rede_ro.sqlite (R-Tree+FTS)                                              :data:packages
   clientes_ro.sqlite (FTS)                                                 :data:device
   enderecos_ro.sqlite                                                      :core:geo :core:common
   padrao_ro.pmtiles, satelite_ro.pmtiles  Drive privado (Service Account)  :core:designsystem
   manifest_ro.json (+ assinatura)
```

### Pacote de região
(2.8.0: saiu `municipios_<uf>.sqlite`; entraram `enderecos_<uf>.sqlite` e o `padrao_<uf>.pmtiles` passou a ser o mapa do Google.)

| Arquivo | Conteúdo | Uso no app |
|---|---|---|
| `rede_<uf>.sqlite` | camadas, elementos (geometria simplificada WKB, código, rótulo, tipo), atributos JSON, R-Tree, FTS4 por código | desenhar rede por viewport, identificar, buscar ativo |
| `clientes_<uf>.sqlite` | UC, cliente, conta, medidor, livro, rota, coordenada; FTS4 | buscar UC/medidor/cliente no sGis; UCs no mapa |
| `enderecos_<uf>.sqlite` | CNEFE 2022 do IBGE: rua, bairro, urbano/rural, município | endereço offline do carimbo do sFoto e do popup do sGis |
| `padrao_<uf>.pmtiles` | mapa do Google (raster z0-16), antes OSM vetorial | camada Padrão |
| `satelite_<uf>.pmtiles` | satélite da UF (Sentinel-2 ou recorte autorizado; origem declarada no arquivo) | camada satélite opcional, mesclada com o padrão |
| `manifest_<uf>.json` + `.sig` | versão, arquivos, tamanhos, SHA-256; assinatura ECDSA P-256 (DER, Base64) | atualização segura |

### Dados criados no celular
Nenhum registro de campo é criado nem enviado: o app só consulta o pacote da região. O sFoto grava fotos e vídeos
em `Pictures/sHub` e `Movies/sHub`. O Worker não tem rota de escrita (desde o v5).

## Marcos

| # | Entrega | Pronto quando | Situação (09/11/2026) |
|---|---|---|---|
| M0 | Repositório, esqueleto Android multi-módulo, design system, CI | build + testes + lint verdes | ✅ local verde; CI criado (roda no primeiro push) |
| M1 | Pipeline do pacote de região + assinatura | pacote RO gerado e validado por testes | ✅ RO: 1,88 mi elementos, 89.071 UCs |
| M2 | Worker v4 (convite, aparelhos, manifesto assinado, download, upload) | testes do Worker verdes, deploy | ✅ 11/11 testes; deploy em 10/11/2026 (versão af47e1a9); convite, ativação e download validados no A23 |
| M3 | App: ativação, sincronização só no Wi-Fi, instalação atômica, hub | A23 baixa o pacote RO | 🟡 pronto no app; teste ponta a ponta depende do deploy (pacote validado no A23 por adb) |
| M3.1 | 2.2.0: sem ativação nem importação por pasta; "Verificar atualizações" com aviso e download; Worker v5 aberto | A23 | ✅ 11/11/2026 (Worker v5 4e02dc02) |
| M4 | sGis: mapa, elementos GPKG, identificar, busca, rota | A23 com pacote RO | ✅ validado no A23 (10/11/2026: escopo reduzido a localizar e mostrar informações) |
| M5 | ~~sRota~~ | — | ❌ removido a pedido (09/11/2026): a busca de UC/cliente/medidor fica no sGis |
| M6 | sFoto (porte fiel do original) | foto e vídeo com carimbo | ✅ no A23 (10/11/2026): foto 3060×4080, vídeo 4:3 1080×1440, endereço híbrido offline/Wi-Fi, galeria e lixeira; achados da revisão corrigidos |
| M7 | ~~Dados de campo~~ | — | ❌ removido a pedido (10/11/2026): app objetivo, sem foto/anomalia/favoritos no sGis |
| M8 | Release assinada, documentação, relatório | APK publicado, docs atualizadas | 🟡 release assinada gera; publicação depende do deploy |
