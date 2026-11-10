# Funções do sHub

O sHub é único e objetivo: **localizar elementos da rede elétrica e clientes, mostrar suas informações e gerar rota
no Google Maps**, além da câmera de campo sFoto. Tudo offline; atualização só no Wi-Fi.

Legenda: ✅ feito e testado no Galaxy A23 · 🟡 feito em parte · ⬜ não feito.

## sGis

| Função | Estado | Observação |
|---|---|---|
| Mapa base offline: Padrão e Satélite | ✅ | engrenagem → **Configurações** → Mapas (mesmo padrão das configurações do sFoto) |
| Elementos da rede (GPKG) com ícones e cores do sGis original | ✅ | Configurações → **Elementos GPKG**: marcar/desmarcar cada camada, com ícone, quantidade e zoom mínimo |
| Clientes no mapa | ✅ | **só o cliente pesquisado** aparece; nenhuma UC é desenhada por padrão |
| Busca: UC, medidor, cliente, código de ativo, coordenada (UTM/decimal/GMS) | ✅ | offline, sem acento e por prefixo |
| Toque em elemento | ✅ | informações do banco de dados + **Copiar info** + **Ir até** (rota no Google Maps) |
| Toque longo no mapa (Ponto no mapa) | ✅ | município, UTM (SIRGAS 2000) uma única vez, decimal e GMS; Copiar info e Ir até |
| Barra de escala | ✅ | varia com o zoom (1, 2, 5 × 10ⁿ m) |
| Minha localização | ✅ | |

Removidos de propósito: foto, anomalia e favoritos no elemento; medir, coletar, rastro GPS, exportação, registros de
campo, mapa híbrido, balão de GPS ±m/UTM e as opções de configuração do mapa.

## sFoto (porte fiel do sFoto original)

| Função | Estado | Observação |
|---|---|---|
| Carimbo na foto e no vídeo | ✅ | UTM, GEO, altitude (±precisão), azimute (N/NE/L/SE/S/SO/O/NO), data e hora, endereço, nome do usuário, cada um com seu ícone |
| Posição do carimbo | ✅ | 4 cantos e meio inferior; logo no canto diagonal oposto |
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
| Endereço | ✅ | híbrido: "Cidade-UF" sempre offline pelo pacote de municípios da região; rua e bairro pelo Geocoder do Android **só no Wi-Fi sem cobrança** (nunca dados móveis). Sem pacote e sem Wi-Fi fica sem endereço — nunca repete o endereço de outro lugar |
