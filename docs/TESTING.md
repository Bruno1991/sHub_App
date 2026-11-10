# Testes

## Automatizados

| Onde | Comando | Cobre |
|---|---|---|
| Android | `cd android && ./gradlew test lint :app:assembleRelease` | UTM e geodésia (comparado com pyproj), leitura de coordenadas, manifesto assinado pelo pipeline aceito e adulterado rejeitado, codec de geometria, normalização da busca, ordem natural, rótulos de atributos, carimbo do sFoto (inclusive linha de endereço), EXIF ASCII, lixeira do sFoto (dias restantes, nome original), índice de mídia (poda, JSON corrompido, data de captura); lint sem erros; release com R8 |
| Pipeline | `cd pipeline && .venv/Scripts/python -m pytest -q tests` | normalização, codec, rede em 3 sistemas de referência, clientes (ordem e mescla de duplicatas), assinatura |
| Worker | `cd server/worker && npm test` | convite, ativação, assinatura das requisições, revogação, catálogo, download, upload |

O CI (`.github/workflows/ci.yml`) roda os três a cada push/PR.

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

## Ainda não validado

- Fluxo ponta a ponta com o servidor (convite → ativação → download no Wi-Fi → envio de registros → atualização
  do app): depende do deploy do Worker v4.
- APK de release no aparelho (o debug foi validado; o release com R8 compila).
- Uso real em campo (sol forte, luvas) e consumo de bateria.
