# Funções do sHub

O sHub é único e objetivo: **localizar elementos da rede elétrica e clientes, mostrar suas informações e gerar rota
no Google Maps**, além da câmera de campo sFoto. Tudo offline; atualização automática só no Wi-Fi (o que o usuário pede também por dados móveis).

Legenda: ✅ feito e testado no Galaxy A23 · 🟡 feito em parte · ⬜ não feito.

## sGis

| Função | Estado | Observação |
|---|---|---|
| Mapa base offline: Padrão e Satélite | ✅ | engrenagem → **Configurações** → Mapas (mesmo padrão das configurações do sFoto) |
| Mapa padrão do Google e endereços por UF (2.8) | 🟡 | `padrao_<uf>.pmtiles` (Google Maps camada "mapa", raster WebP z0-16, polígono da UF + 10 km, com os nomes das ruas do Google) é a camada Padrão e baixa com os dados da UF; `enderecos_<uf>.sqlite` (CNEFE/IBGE com bairro, urbano/rural e município) vale em qualquer camada. Ao abrir o app o sGis começa no Padrão. Substitui o mapa mundial do 2.7 (OSM); o pacote da raiz de 16/11 foi descartado. A publicar e validar no A23 |
| Camada satélite opcional (2.7) | 🟡 | Atualizações → **Camada satélite** por região, em três estados: opcional (**Baixar**), instalada (**Remover**) e versão nova no servidor (**Atualizar** e **Remover**); só quem pede baixa e atualiza (tipo `satellite_uf`: apps antigos não baixam sozinhos); desistir, cancelar ou falhar desfaz o pedido. No sGis se mescla com o padrão (o padrão aparece onde não há imagem). RO: Google WebP z0-16, ~14 GB. Mescla vista no A23 com o Sentinel |
| Camadas da rede guardadas por chave estável (2.7) | 🟡 | a escolha de camadas desligadas sobrevive a um GPKG com tabela nova; camada nova aparece ligada; a escolha do 2.6 é migrada sozinha |
| Satélite detalhado por município (2.4) | 🟡 | cada município baixado traz `satelite-<origem>_<uf>_<município>_z<min>-<max>.pmtiles` (ex.: CBERS-4A 2 m do sMosaic), desenhado por cima do satélite da UF; fora dos municípios baixados continua o satélite da UF (ou o mapa padrão, 2.7). A validar no A23 |
| Escolha de municípios (2.4; seletor 2.6) | 🟡 | Atualizações → **Adicionar municípios**: seletor em tela cheia com busca, caixas de marcar ("Marcar todos" da busca) e **Baixar N · tamanho**; os baixados ficam numa linha recolhida em "No aparelho", com Remover. Atualizações só dos municípios já baixados. Botão visto no A23 em 14/11/2026; seletor a validar |
| Nomes das ruas no satélite (2.1; removido no 2.8) | ⬜ | o ajuste saiu: com o pacote novo não há rótulos vetoriais sobre o satélite (só se ainda houver um `padrao_<uf>` antigo instalado) |
| Escolha de região (2.1; removida no 2.8) | ⬜ | o seletor **Região** saiu das Configurações do sGis (que ficam só com **Mapas** e **Elementos GPKG**) |
| Versões dos bancos (2.1; removido no 2.8) | ⬜ | os submenus de **Dados da região** (e o item em Sobre) saíram; o crédito das fontes fica em Sobre → **Fontes dos dados** (UF + municípios) |
| Elementos da rede (GPKG) com ícones e cores do sGis original | ✅ | Configurações → **Elementos GPKG**: marcar/desmarcar cada camada, com ícone, quantidade e zoom mínimo |
| Clientes no mapa | ✅ | **só o cliente pesquisado** aparece; nenhuma UC é desenhada por padrão |
| Busca: UC, medidor, cliente, código de ativo, coordenada (UTM/decimal/GMS) | ✅ | offline, sem acento e por prefixo |
| Toque em elemento | ✅ | informações do banco de dados + **Copiar info** + **Ir até** (rota no Google Maps) |
| Toque longo no mapa (Ponto no mapa) | ✅ | município, UTM (SIRGAS 2000) uma única vez, decimal e GMS; Copiar info e Ir até |
| Barra de escala | ✅ | varia com o zoom (1, 2, 5 × 10ⁿ m) |
| Minha localização | ✅ | |

Removidos de propósito: foto, anomalia e favoritos no elemento; medir, coletar, rastro GPS, exportação, registros de
campo, mapa híbrido como modo separado, balão de GPS ±m/UTM e as opções de configuração do mapa. Os nomes das ruas
sobre o satélite voltaram a pedido do usuário (10/11/2026) como um ajuste do modo Satélite.

## Início e dados

| Função | Estado | Observação |
|---|---|---|
| Versões na Home | ✅ | Desde o 2.6, embaixo do "sHub": "App x" e os municípios baixados (2.8: o tamanho dos dados saiu, fica em Configurações → Armazenamento), sem região nem estado (visto no A23 em 14/11/2026); aviso discreto quando os dados têm mais de 30 dias |
| Verificar atualizações (2.2) | ✅ | Botão na Home e em Atualizações (Wi-Fi ou dados móveis). Se o servidor tiver arquivos mais recentes que os instalados, a Home avisa ("Há arquivos mais recentes que os seus: app X e dados Y") com **Baixar atualização**, que já baixa e mostra o progresso. O resultado (ou o erro) aparece dentro do próprio cartão "Atualizações", com "Verificado em dd/mm/aaaa hh:mm" embaixo (2.2.2, sem cartão separado no topo). Validado no A23 em 12/11/2026 |
| Home como hub de ferramentas (2.5) | 🟡 | "Ferramentas" (sGis, sFoto), engrenagem de **Configurações** no topo (com ponto quando há atualização), aviso compacto e a linha de Atualizações. Validado no emulador (Android 14) em 13/11/2026; falta o A23 |
| Configurações do app (2.5) | 🟡 | Atualizações, Armazenamento, Sobre (versão, dados, fontes). Tocar 7 vezes na versão liga o **modo de testes** e o **Canal de teste** (docs/UPDATES.md §3). Validado no emulador |
| Atualizações no padrão de loja (2.5) | 🟡 | Resumo com **Atualizar tudo · X MB** (dados e app numa tarefa), progresso com cancelar, "Atualizações disponíveis" (versão atual → nova, tamanho), "No aparelho" (remover com confirmação), "Disponível para baixar", "Baixar municípios" com busca, armazenamento e ajustes de atualização automática. Download de RO (763 MB) e de Cacoal validados no emulador contra o Worker de produção |
| Atualização automática (2.5) | 🟡 | WorkManager a cada 6 h, só no Wi-Fi sem cobrança e com espaço; baixa e instala o que o usuário já tem (padrão: só carregando) e avisa por notificação; o APK fica pronto e a notificação leva à instalação (o Android exige o toque). Worker executado no emulador (SUCCESS) |
| Downloads em paralelo e em segundo plano (2.6) | 🟡 | Até 3 ao mesmo tempo, cada um com progresso e "x"; continuam com a tela bloqueada ou o app minimizado (notificação com progresso e Cancelar). Base de RO (763 MB) baixada no A23 em 14/11/2026; paralelo e tela bloqueada a validar |
| Dados móveis (2.6) | 🟡 | O que o usuário manda baixar pode ir por dados móveis; acima de 1 GB o app pergunta antes; se o Wi-Fi cair num download grande, pergunta se continua pelos dados (tela e notificação). Automática e endereço do sFoto só no Wi-Fi. A validar no A23 |
| Entrega mais leve e robusta (2.5) | 🟡 | Bancos baixados comprimidos (gzip: rede 380 → ~101 MB) quando o servidor oferece; catálogo com ETag (verificar sem mudança é quase grátis); confere espaço antes de baixar; retoma depois de quedas; portal de Wi-Fi (hotel) não apaga o que já foi baixado; erros sempre em português |
| Sem ativação (2.2) | ✅ | Convite, ativação e importação por pasta removidos; quem tem o APK baixa os dados pelo Worker (fase de testes, ver SECURITY.md) |

## sFoto (porte fiel do sFoto original)

| Função | Estado | Observação |
|---|---|---|
| Carimbo na foto e no vídeo | ✅ | UTM, GEO, altitude (±precisão), azimute (N/NE/L/SE/S/SO/O/NO), data e hora, endereço, nome do usuário, cada um com seu ícone |
| Posição do carimbo | ✅ | 4 cantos e meio inferior; logo no canto diagonal oposto |
| Posição antiga marcada (2.7) | 🟡 | sem sinal do GPS por mais de 30 s, o carimbo (e os metadados) ganham "GPS: última posição há N s/min/h"; GPS, bússola e relógio param com o app em segundo plano. A validar no A23 |
| Acessibilidade (2.7) | 🟡 | obturador anunciado como botão ("Tirar foto", "Gravar vídeo", "Parar gravação"), flash com o modo atual, galeria rotulada; textos da tela em `strings.xml`. A validar com TalkBack |
| Cor da fonte | ✅ | Amarelo, Verde, Ciano, Magenta, Vermelho, Laranja, Branco |
| Fundo de alto contraste, grade 3x3, som do obturador | ✅ | |
| Tela da câmera | ✅ | obturador menor e barras mais finas; prévia de foto mais alta que 3:4 sem cortar o carimbo (limite calculado da margem do carimbo) |
| Logo | ✅ | Nenhuma ou um dos logos SVG embutidos |
| Foto | ✅ | `Pictures/sHub/sHub_yyyyMMdd_HHmmss_SSS.jpg` em resolução máxima (3060×4080 no A23), carimbo desenhado na imagem com o mesmo desenho da prévia, EXIF (data, GPS, altitude, direção, software, operador, endereço) |
| Vídeo com áudio | ✅ | `Movies/sHub/sHub_VID_yyyyMMdd_HHmmss.mp4` em 4:3 (1080×1440 no A23), com áudio; carimbo inteiro, sem recorte |
| Flash (auto/ligado/desligado), trocar câmera, atualizar localização | ✅ | |
| Foco por toque | ✅ | anel branco no ponto tocado; verde quando a câmera confirma o foco |
| Celular deitado | ✅ | a tela fica em retrato e só os ícones giram; o carimbo segue a posição da câmera e a foto/vídeo saem deitados (4080×3060), com o carimbo em pé |
| Galeria sHub | ✅ | só a mídia do próprio app; deslizar entre fotos/vídeos ("n / total"), barra de avanço no vídeo, Metadados (Copiar metadados, Gerar rota no Google Maps), compartilhar, mover para a Lixeira; tocar e segurar seleciona vários (selecionar tudo, compartilhar, mover para a Lixeira) |
| Salvamento | ✅ | voltar, abrir a galeria ou sair logo após o disparo não perde a foto: a saída espera o quadro chegar (~1 s) e a gravação termina fora da tela; o mesmo vale para os dados do vídeo ao sair gravando. Índices internos gravados de forma atômica |
| Lixeira | ✅ | o que sai da galeria fica 30 dias e depois é apagado; restaurar ou excluir de vez (um, vários ou esvaziar); Android 11+ usa a lixeira do sistema, Android 8–10 uma pasta interna do app (caminho do Android 8–10 sem teste em aparelho) |
| Endereço | ✅ | **offline (2.3; banco da UF no 2.8)**: "Rua - Bairro - Cidade-UF" sem internet pelo `enderecos_<uf>.sqlite` (baixa junto com os dados; vale em qualquer camada): rua pelo endereço do Censo 2022 (CNEFE/IBGE) mais próximo (≤ 40 m); bairro, urbano/rural e município pelos setores do IBGE (sem o `municipios_<uf>` do 2.7). Zona rural: só a rua quando há dado perto (ex.: "Linha 184"), senão "Cidade-UF". O Geocoder do Android só completa o que faltar no Wi-Fi sem cobrança, e nunca na zona rural. Sem o banco de endereços e sem Wi-Fi fica sem endereço — nunca repete o endereço de outro lugar |
