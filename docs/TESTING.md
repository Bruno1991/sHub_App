# Testes

## Automatizados

| Onde | Comando | Cobre |
|---|---|---|
| Android | `cd android && ./gradlew test lint :app:assembleRelease` | UTM e geodésia (comparado com pyproj), leitura de coordenadas, manifesto assinado pelo pipeline aceito e adulterado rejeitado, codec de geometria, normalização da busca, ordem natural, rótulos de atributos, carimbo do sFoto, EXIF ASCII; lint sem erros; release com R8 |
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
| sFoto (10/11): resolução máxima 4:3 após trocar o controlador por casos de uso diretos | ⬜ aguardando conferência |
| sFoto (10/11): vídeo com carimbo e áudio | ⬜ |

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
