# Roteiros de incidente

O que fazer quando algo dá errado, na ordem. Deploy, publicação no Drive e push continuam exigindo a autorização do
usuário (CLAUDE.md) — inclusive para corrigir um incidente. Comandos a partir da raiz do repositório.

## 1. Chave de assinatura dos manifestos

A chave privada (`C:\dev\.secrets\shub-manifest-signing.pem`) assina os manifestos de dados, do mapa e do app. O app
aceita **uma ou mais** chaves públicas (`config/manifest_public_key.txt`, uma por linha, embutidas no build).

**Backup (fazer agora e a cada troca):** copiar o `.pem` para dois lugares fora do PC (pendrive guardado e cofre de
senhas). Testar a restauração: num diretório temporário,

```bash
cd pipeline
.venv/Scripts/python -c "from pathlib import Path; from shub_pipeline import manifest; manifest.load_signing_key(Path(r'<cópia>.pem')); print('ok')"
```

`ok` = a cópia é o par de uma das chaves do app.

**Troca planejada (chave antiga ainda existe):**
1. Gerar a nova chave fora do repositório (nunca com o caminho de produção):
   `.venv/Scripts/python -c "from pathlib import Path; from shub_pipeline import manifest; manifest.load_or_create_key(Path(r'C:\dev\.secrets\shub-manifest-signing-nova.pem'))"`.
2. Acrescentar a pública nova (`manifest.public_key_b64(...)`) numa linha nova de `config/manifest_public_key.txt`,
   mantendo a antiga. Publicar um app com as duas (versão nova, OPERATIONS.md §3).
3. Esperar os aparelhos atualizarem (Configurações → Sobre mostra a versão; a atualização automática ajuda).
4. Trocar o `.pem` de produção pela chave nova e republicar dados, mapa e app (tudo assinado com a nova).
5. Numa versão seguinte, tirar a pública antiga do arquivo.

**Chave perdida (sem backup):** não há conserto pelo próprio app. Gerar uma chave nova, trocar
`config/manifest_public_key.txt` só por ela, publicar dados e app novos e **reinstalar o app em todos os aparelhos**
(o app instalado recusa tudo assinado com a chave nova, inclusive a atualização). Por isso o backup.

**Chave vazada:** tratar como perdida para a confiança: trocar já (passos da troca planejada, encurtando o 3) e retirar
a pública vazada no app seguinte. Até lá, quem tem a chave consegue publicar dados que o app aceita, se tiver acesso
de escrita ao Drive (a Service Account do Worker só lê).

## 2. Drive e Service Account

**Chave da Service Account trocada ou revogada:** gravar a nova no Worker
(`cd server/worker && npx --no-install wrangler secret put GDRIVE_SA_KEY`). O Worker v9 renova o token sozinho no
primeiro 401; antes do v9 um isolate podia dar 502 por até ~1 h.

**Cota de download do Drive esgotada** (`/download` responde 503 com `Retry-After`, ou o app mostra "Drive com
limite de uso atingido"): a cota da Service Account volta sozinha em até 24 h. Enquanto isso:
- o `/catalog` continua respondendo pelo último catálogo bom do KV (o app vê o que há para baixar);
- os downloads do app retomam do mesmo byte quando a cota volta;
- se for recorrente, ver quem baixa (painel da Cloudflare → Workers → Analytics) — as rotas são abertas e `/tiles`
  é público (pendência P0).

**Drive fora do ar:** nada a fazer no app; o Worker serve o último catálogo bom (mesmo vencido) e para de consultar o
Drive por 60 s a cada falha. `python tools/shub.py status` mostra o que está sendo servido.

## 3. Worker

**Deploy com problema — voltar a versão anterior:**
1. `cd server/worker && npx --no-install wrangler deployments list` (as versões publicadas);
2. `npx --no-install wrangler rollback <id-da-versão-anterior>`;
3. conferir com `python tools/shub.py status` e "Verificar atualizações" no A23.
A tag `worker-deploy-<data>` diz de que commit saiu cada deploy feito pelo `tools/shub.py`.

**Catálogo velho no app depois de publicar:** o Worker guarda o catálogo 60 s na memória e 5 min no KV;
"Verificar atualizações" força a releitura (no máximo uma vez a cada 20 s). Esperar 5 min antes de investigar.

## 4. Publicação ruim (dados, mapa ou app)

O app nunca volta versão: a correção é **publicar de novo** (o pipeline sempre gera versão maior).
1. Corrigir a fonte (ou voltar o arquivo anterior em `.data/sources/`).
2. Gerar e publicar no canal de teste (`--canal teste`), validar no A23 com o canal de teste ligado.
3. Publicar sem `--canal`.

Arquivo grande trocado no mesmo ID não acontece pelo pipeline (sobe como `<nome>.novo` e troca de nome); se alguém
mexer à mão no Drive, `drive_layout.py` mostra o que ficou fora do padrão.

**APK com defeito:** publicar um APK novo com `versionCode` maior (`tools/shub.py publish-app`). O app só aceita
versão maior; o link `sHub_latest.apk` passa a entregar a nova.

## 5. Aparelho perdido ou de alguém que saiu da equipe

Hoje **não há como bloquear** um aparelho (sem ativação desde o 2.2.0): quem tem o app baixa os dados enquanto a URL do
Worker for a mesma. O que dá para fazer agora: trocar o link compartilhado do APK e, se o risco justificar, trocar a
URL do Worker (novo nome no `wrangler.toml` + app novo para a equipe). A solução definitiva (token por aparelho ou
Cloudflare Access) está na lista P0 da avaliação de 15/11/2026.

## 6. Pedido de titular (LGPD)

A base de clientes (nome, CDC, medidor, coordenada) vem da distribuidora e vai para os celulares da equipe. Pedido de
acesso, correção ou exclusão de um titular: encaminhar à distribuidora (controladora); a correção chega aos celulares
na próxima publicação da base (`build_region.py --uf <UF> --skip network municipalities --publish`). Registrar o
pedido e a data da publicação. Base legal e acordo com a distribuidora ainda não estão documentados (pendência).

## 7. Pipeline parou sem assinar

Desde o 2.7.0 o pipeline confere tudo antes de assinar e para com o motivo (`checks.py`). O que a mensagem diz:
- `quick_check falhou` / `não é um banco SQLite íntegro`: o banco gerado ou o mantido está corrompido. Gerar de novo
  (sem `--skip` daquele tipo); se a fonte não estiver no PC, buscar no Drive (`<uf>/fontes/`).
- `tabela X com 0 linha(s)`: fonte vazia ou filtrada demais — conferir o GPKG/JSON antes de publicar.
- `truncado`, `não é um PMTiles`, `tiles … precisa de …`, `não cruzam a área`: o PMTiles está incompleto, é de outro
  tipo (vetorial no lugar do satélite) ou é de outro lugar. Refazer a conversão (`pmtiles convert`) ou o recorte.
A rodada interrompida deixa só `<nome>.partial`, apagado na próxima; o arquivo anterior continua inteiro.
