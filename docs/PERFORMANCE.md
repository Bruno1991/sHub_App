# Desempenho — avaliação de ponta a ponta e plano

> Fase de laboratório regional (só RO, Drive + Worker): os limites de escala do Drive e do Worker estão
> registrados, mas a migração de armazenamento fica para a adoção oficial (PLAN.md, "Fase atual").

Medido em 12/11/2026 (app 2.2.1 release no Galaxy A23, Worker v5 no ar, pacote RO 2026.11.10.2100).

## Onde estamos

| Etapa | Medida | Avaliação |
|---|---|---|
| Partida do app (a frio) | 0,38–0,43 s; 1,36 s na primeira abertura após instalar | boa |
| Memória | Home 78 MB (PSS); sGis aberto 215 MB (94 MB de gráficos, 75 MB nativos) | aceitável |
| sGis: rede ao arrastar o mapa | área nova fica sem rede ~2,5 s; rede completa em ~5 s | **gargalo principal** |
| sGis: volume por tela | centro de Cacoal: z14 ≈ 15 mil feições, z12 ≈ 12 mil; consulta só no PC: 0,48 s / 0,27 s; limite de 6.000 por camada trunca | causa do gargalo |
| Pacote RO | 860,8 MB: rede 362, satélite 330, detalhe 98, padrão 51, clientes 19, municípios 0,1 | grande; atualização é por arquivo inteiro |
| Worker: download | ~25 MB/s pelo Worker (100 MB em 4 s, 1º byte em 1 s) | não é gargalo; no campo manda o Wi-Fi |
| Worker: verificação | v5: 3,4 s forçada, até ~10 s em isolate frio, 0,2 s em cache | v6 pronto (ver abaixo) |
| APK | 28,3 MB | ok |

### Por que o mapa demora

A cada parada da câmera o `GisController` consulta o R-Tree de cada camada (`NetworkDb.query`), monta um GeoJSON
com milhares de feições em Kotlin e o MapLibre reprocessa tudo (parse + tiling no aparelho). O custo cresce com a
densidade da rede e se repete a cada arrasto; o limite de 6.000 por camada esconde parte da rede em áreas densas.

## Plano (por ganho/esforço)

1. **Rede em vector tiles (maior ganho).** O pipeline gera `rede_<uf>.pmtiles` (MVT, simplificação por zoom, mesmas
   camadas e `min_zoom`), entregue pelo manifesto como os outros mapas. O MapLibre desenha nativo, sem consulta nem
   GeoJSON por arrasto; o SQLite fica só para identificar (toque → `queryRenderedFeatures` → id → `detail`), busca e
   ficha. Esperado: rede instantânea ao arrastar, sem truncamento, menos memória. Esforço: médio (pipeline +
   `MapStyle` + toque). Medir antes/depois no A23 com o mesmo arrasto.
2. **Atualização incremental.** Hoje mudar um poste obriga a baixar 362 MB. Dividir rede e clientes por município
   (ou publicar diferenças binárias) e manter a troca atômica por manifesto. Esperado: atualização mensal de poucos MB.
3. **Satélite próprio.** Trocar o `satelite_ro.pmtiles` (Sentinel-2 2024, com lacunas pretas) por mosaico do sMosaic,
   WebP; corrigir a cor do CBERS de Cacoal. Ganho de qualidade, tamanho igual ou menor.
4. **Worker** (v9 no ar desde 16/11/2026, com o pacote da raiz: mapa e endereços; sem mudança no 2.8.0): `/catalog` (uma verificação = um
   pedido, ETag/304), Drive lido em 2 listagens paginadas (raiz + todas as regiões numa consulta), cache no KV entre
   isolates, `force` limitado a 1 releitura a cada 20 s, ID novo relido antes de 404, token renovado em 401 e tempo
   limite nas chamadas ao Drive. Falta: limite de requisições por IP, já que as rotas são abertas (P0 da avaliação).
5. **Primeira abertura.** Baseline Profile (`androidx.profileinstaller`) para a primeira partida e a primeira abertura
   do sGis.
6. **Medição contínua.** Tempo de consulta/desenho por arrasto em log de debug e um roteiro fixo no A23 (abrir, arrastar
   3×, buscar UC) para comparar versões.
