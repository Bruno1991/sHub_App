# Funções do sHub

O sHub é único e objetivo: **localizar elementos da rede elétrica e clientes, mostrar suas informações e gerar rota
no Google Maps**, além da câmera de campo sFoto. Tudo offline; atualização só no Wi-Fi.

Legenda: ✅ feito e testado no Galaxy A23 · 🟡 feito em parte · ⬜ não feito.

## sGis

| Função | Estado | Observação |
|---|---|---|
| Mapa base offline: Padrão e Satélite | ✅ | engrenagem → **Configurações** → Mapas (mesmo padrão das configurações do sFoto; tela nova ainda não conferida no aparelho) |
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
| Tela da câmera | 🟡 | obturador menor e barras mais finas; prévia de foto mais alta que 3:4 sem cortar o carimbo (limite calculado da margem do carimbo). Não conferido no aparelho |
| Logo | ✅ | Nenhuma ou um dos logos SVG embutidos |
| Foto | 🟡 | `Pictures/sHub/sHub_yyyyMMdd_HHmmss_SSS.jpg`, EXIF (data, GPS, altitude, direção, software, operador, endereço); resolução máxima 4:3 corrigida, aguardando conferência no aparelho |
| Vídeo com áudio | 🟡 | `Movies/sHub/sHub_VID_yyyyMMdd_HHmmss.mp4`; ainda não gravado no aparelho nesta versão |
| Flash (auto/ligado/desligado), trocar câmera, atualizar localização | ✅ | |
| Galeria sHub | 🟡 | só a mídia do próprio app; deslizar entre fotos/vídeos, barra de avanço no vídeo, Metadados (Copiar metadados, Gerar rota no Google Maps), compartilhar, excluir. Deslize ainda não conferido no aparelho |
| Endereço | 🟡 | Geocoder do Android: precisa de internet; offline o carimbo fica sem endereço (como no original) |
