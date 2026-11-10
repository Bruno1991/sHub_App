# Funções: referências × sHub

Inventário funcional feito a partir dos apps de referência (telas, textos e configurações do QField e do Timestamp Camera).
**Nenhum código, imagem ou layout desses apps foi copiado**: as funções foram reescritas do zero.

Diferenciais do sHub (o que os dois não têm):
- **Busca de UC, medidor, cliente e ativo da rede**, offline, sem acento e por prefixo.
- **Satélite offline** (Sentinel-2 em PMTiles) com a rede por cima e opacidade ajustável.
- **Mini mapa no carimbo da foto com a rede elétrica**: poste, trafo, chave e vão perto de onde a foto foi tirada, com o cone de direção da câmera.
- Município offline (malha IBGE) e UTM SIRGAS 2000 em tudo.

Legenda: ✅ feito e testado no Galaxy A23 · 🟡 feito em parte · ⬜ não feito.

## sGis × QField

| Função (QField) | sHub | Observação |
|---|---|---|
| Mapa base offline | ✅ | padrão (OSM/Protomaps), satélite e híbrido |
| Camadas: ligar/desligar, legenda por cor | ✅ | rede por camada, UCs, meus registros; opacidade do satélite |
| Identificar elemento e ver atributos | ✅ | rótulos em português; equipamento ganha do poste no toque |
| Busca (localizador) | ✅ | UC, medidor, cliente, código de ativo, coordenada (UTM/decimal/GMS) e favoritos |
| Posição GPS e seguir | ✅ | |
| Painel de posicionamento | ✅ | UTM/GMS, altitude, precisão H e V, velocidade, rumo, satélites em uso/visíveis |
| Rastro GPS (tracking) | ✅ | serviço em primeiro plano, filtro de precisão (30 m) e de passo (3 m/30 s), continua com a tela desligada e após reinício do app |
| Medir distância e área | ✅ | |
| Coletar ponto, linha e área | ✅ | vértice na mira ou no GPS |
| Encaixe (snapping) | ✅ | encaixa em poste/trafo/chave da rede (raio ~16 dp) |
| Formulário de atributos | 🟡 | categorias + descrição fixas; anomalia com tipo e gravidade. Formulário configurável por camada: ⬜ |
| Editar / excluir feição | 🟡 | edita título e observação e exclui enquanto não enviado. Editar vértices (reshape/split/anel): ⬜ |
| Fotos anexadas | ✅ | foto pelo sFoto com o código do registro; botão "Fotos (n)" |
| Favoritos (bookmarks) | ✅ | |
| Barra de escala | ✅ | |
| Exportar dados | ✅ | GeoJSON, KML e CSV (com UTM e WKT) pelo compartilhar do Android |
| Sincronização | ✅ | só Wi-Fi, pelo Worker (QFieldCloud não se aplica) |
| GNSS externo (Bluetooth/TCP/UDP/serial) | ⬜ | próximo passo útil para precisão submétrica |
| Navegação até ponto | 🟡 | linha-guia (distância e rumo) e abrir no app de navegação; modo "stakeout" dedicado: ⬜ |
| Perfil de elevação | ⬜ | precisa de modelo de terreno (MDT) no pacote |
| Operações COGO (ponto por distância/azimute) | ⬜ | |
| Impressão / layout em PDF | ⬜ | |
| Abrir projetos/camadas do usuário (GPKG, SHP) | ⬜ | hoje só o pacote da região |

## sFoto × Timestamp Camera

| Função (Timestamp) | sFoto | Observação |
|---|---|---|
| Data e hora no carimbo | ✅ | com segundos |
| Localização (coordenadas) | ✅ | UTM SIRGAS 2000 + decimal opcional |
| Endereço | 🟡 | município offline (IBGE); rua/número exigiria geocodificação (online) ou base de logradouros: ⬜ |
| Altitude e velocidade | ✅ | cada um opcional |
| Bússola desenhada + azimute | ✅ | norte verdadeiro (declinação magnética) |
| Mini mapa no carimbo (padrão/satélite, tamanho) | ✅ | offline e **com a rede elétrica** |
| Texto personalizado, várias linhas | ✅ | até 4 linhas; lista de textos salvos; importar de .txt |
| Logo / marca d'água (tamanho, opacidade) | ✅ | |
| Estilo, posição (6 cantos), tamanho e cor da fonte, opacidade do fundo | ✅ | |
| Ordem dos itens do carimbo (arrastar) | ⬜ | ordem fixa e lógica (data → posição → direção → ativo → texto → nº) |
| Número sequencial | ✅ | com reinício |
| Prefixo do nome do arquivo | ✅ | |
| Manter foto original | ✅ | salva também sem carimbo |
| Grade, flash, temporizador (3/5/10 s), câmera frontal | ✅ | |
| Zoom por pinça e foco por toque | ✅ | |
| Carimbar foto existente da galeria | ✅ | data do EXIF; o Android remove a localização ao escolher pela galeria, então o app **pergunta** antes de usar a posição atual |
| Tags no EXIF | ⬜ | o EXIF já leva GPS, direção, datum, erro e a descrição completa |
| Vídeo com carimbo | ⬜ | exige gravação com sobreposição (OpenGL); trabalho grande |
| Enviar por e-mail após a foto | ⬜ | contraria o "100% offline"; compartilhar manual funciona |
| Balanço de branco, trava de foco, modo economia | ⬜ | |
| Foto por intervalo | ⬜ | |
