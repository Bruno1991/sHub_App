# sHub — Plano de engenharia (v2, do zero)

## Produto

Hub de ferramentas de campo para eletricistas, **100% offline**; dados e app atualizados **somente no Wi-Fi**.

| Ferramenta | O que é | Referência funcional |
|---|---|---|
| **sGis** | Mapa de campo: padrão/satélite offline, rede elétrica, identificar elemento, busca (ativo, UC, medidor, cliente, coordenada), GPS/rastro, medir, registrar pontos/anomalias com formulário, exportar. | QField (funcionalidades públicas) + extras |
| **sRota** | Rota de leitura/atendimento: escolher livro/rota → UCs em sequência no mapa e em lista, próxima/anterior, marcar situação, progresso, navegação. | — |
| **sFoto** | Câmera técnica com carimbo: data/hora, UTM/GEO, altitude, precisão, azimute, endereço/município offline, ativo/UC, observação, logo, modelos de cor. | Timestamp Camera (funcionalidades públicas) |

Nenhum código de terceiros descompilado é usado. Tudo é escrito do zero.

## Princípios

1. **O servidor prepara, o celular só consome.** Pacotes por região já indexados; o celular baixa, confere e troca o arquivo.
2. **Offline por padrão.** Nenhuma tela depende de rede. Rede só no Wi-Fi sem cobrança, e o download pausa se o Wi-Fi cair.
3. **Integridade ponta a ponta.** Manifesto assinado (ECDSA P-256/SHA-256) com SHA-256 de cada arquivo; chave pública embutida no app.
4. **Identidade por aparelho, sem login.** Convite de uso único + chave EC no Android Keystore + requisições assinadas.
5. **Telas pequenas, lógica testável.** Fluxo de estado unidirecional; MapLibre só dentro de `:feature:gis`.
6. **Medido, não suposto.** Metas de desempenho verificadas no celular real.

## Arquitetura

```text
pipeline/ (Python, PC)                 server/worker (Cloudflare)          android/ (Kotlin)
 fontes: GPKG rede, JSON clientes,      /manifest  (manifesto assinado)     :app
         PMTiles padrão/satélite,  ──▶  /download/:id (Range)        ──▶   :feature:home  :feature:gis
         IBGE municípios                /enroll /i/:convite                 :feature:route :feature:camera
 saída por região (ex. RO):             /upload  (dados de campo)           :feature:sync
   rede_ro.sqlite (R-Tree+FTS)          /admin/* (convites, aparelhos)      :data:packages :data:field
   clientes_ro.sqlite (FTS+rotas)       KV: aparelhos/convites              :data:device
   municipios_ro.sqlite                 Drive privado (Service Account)     :core:geo :core:common
   padrao_ro.pmtiles, satelite_ro.pmtiles                                   :core:designsystem
   manifest_ro.json (+ assinatura)
```

### Pacote de região
| Arquivo | Conteúdo | Uso no app |
|---|---|---|
| `rede_<uf>.sqlite` | camadas, elementos (geometria simplificada WKB, código, rótulo, tipo), atributos JSON, R-Tree, FTS4 por código | desenhar rede por viewport, identificar, buscar ativo |
| `clientes_<uf>.sqlite` | UC, cliente, conta, medidor, livro, rota, coordenada; FTS4; índice (livro, rota, conta) | buscar UC/medidor/cliente; sRota |
| `municipios_<uf>.sqlite` | contornos IBGE + R-Tree | município offline no carimbo do sFoto |
| `padrao_<uf>.pmtiles` | OSM vetorial (Protomaps) | mapa padrão |
| `satelite_<uf>.pmtiles` | Sentinel-2 (ou imagem licenciada) | mapa satélite |
| `manifest_<uf>.json` + `.sig` | versão, arquivos, tamanhos, SHA-256; assinatura ECDSA P-256 (DER, Base64) | atualização segura |

### Dados de campo (criados no celular)
`field.db` (Room): anomalias com formulário, situação das UCs na rota (chave: livro, rota, CDC), fotos (metadados).
Fila de envio: no Wi-Fi, sobe para `/upload` (registros apenas acrescentados; sem conflito).

## Marcos

| # | Entrega | Pronto quando | Situação (09/11/2026) |
|---|---|---|---|
| M0 | Repositório, esqueleto Android multi-módulo, design system, CI | build + testes + lint verdes | ✅ local verde; CI criado (roda no primeiro push) |
| M1 | Pipeline do pacote de região + assinatura | pacote RO gerado e validado por testes | ✅ RO: 1,88 mi elementos, 89.071 UCs |
| M2 | Worker v4 (convite, aparelhos, manifesto assinado, download, upload) | testes do Worker verdes, deploy | 🟡 11/11 testes; **deploy pendente de autorização** |
| M3 | App: ativação, sincronização só no Wi-Fi, instalação atômica, hub | A23 baixa o pacote RO | 🟡 pronto no app; teste ponta a ponta depende do deploy (pacote validado no A23 por adb) |
| M4 | sGis: mapa, rede, identificar, busca, GPS, medir, anomalias | A23 com pacote RO | ✅ validado no A23; **rastro GPS e exportação ainda não feitos** |
| M5 | sRota | rota real percorrida no A23 | ✅ fluxo validado no A23 (rota real ainda não percorrida em campo) |
| M6 | sFoto | foto com carimbo completo offline | ✅ 3000×4000, carimbo + EXIF validados no A23 |
| M7 | Dados de campo: anomalias com formulário + envio | registro sobe ao conectar no Wi-Fi | 🟡 gravação local validada; envio depende do deploy |
| M8 | Release assinada, documentação, relatório | APK publicado, docs atualizadas | 🟡 release assinada gera; publicação depende do deploy |
