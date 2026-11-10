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
| sGis: híbrido (Sentinel-2 + vias + rede) | ✅ (10 m/pixel: borrado em zoom de rua, limitação da imagem) |
| sGis: anomalia registrada no outbox | ✅ |
| sFoto: carimbo com município offline, UTM, altitude, ±GPS, azimute | ✅ 3000×4000, EXIF conferido |
| sGis: coleta de ponto com encaixe no poste + formulário | ✅ vértice exatamente sobre o poste (id 340573) |
| sGis: rastro GPS em segundo plano, retomado após reinstalação, salvo simplificado | ✅ 14 pontos → linha de 2 vértices, serviço `location` encerrado |
| sGis: painel de posicionamento | ✅ ±4,4 m H / ±4,3 m V, 21 de 40 satélites |
| sGis: lista de registros e exportação GeoJSON/KML/CSV | ✅ 3 arquivos gerados, compartilhar aberto (nada enviado) |
| sFoto: mini mapa offline com a rede, bússola, cone de direção | ✅ na foto final 3000×4000 |
| sFoto: carimbar foto da galeria | ✅ pede confirmação antes de usar o GPS atual |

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
