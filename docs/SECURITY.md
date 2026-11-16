# Segurança

## O que é protegido

| Ativo | Ameaça | Controle |
|---|---|---|
| Base de clientes e rede (dados da distribuidora) | download por quem não é da equipe | **fase de testes (desde o 2.2.0 / Worker v5; v9 no ar): sem controle de acesso.** O Drive continua privado (só a Service Account lê), mas o Worker entrega a qualquer app que pedir. O controle é o dono da pasta `energisa-data` decidir com quem compartilha o link do APK. |
| Integridade dos dados no celular | arquivo trocado no caminho ou no Drive | manifesto assinado (ECDSA P-256) verificado com as chaves públicas embutidas no app (uma ou mais: troca de chave, RUNBOOKS.md §1); SHA-256 de cada arquivo |
| Pacote publicado | banco pela metade ou mapa truncado assinado e espalhado para a frota | conferência antes de assinar (`pipeline/shub_pipeline/checks.py`): `quick_check`, tabelas e contagens de cada banco; cabeçalho, tipo, zooms, limites e tamanho de cada PMTiles |
| Atualização do app | APK malicioso | manifesto do app assinado + SHA-256; o Android exige a mesma assinatura de release |
| Dados de campo | perda ou cópia | ficam no armazenamento privado do app; backup e transferência entre aparelhos desativados |

## Decisões

- **Sem login e sem ativação** (decisão do usuário em 11/11/2026, fase de testes). A ativação por convite com chave
  no Keystore e requisições assinadas existiu até o 2.1.0 / Worker v4 (ver histórico do git) e pode voltar quando a
  distribuição definitiva for decidida.
- **Só HTTPS, só CAs do sistema** (`network_security_config`); CAs instaladas pelo usuário não são aceitas.
- **Rede**: a atualização automática e o endereço do sFoto só usam Wi-Fi sem cobrança; dados móveis só no download
  que o usuário pede, com aviso antes acima de 1 GB (UPDATES.md §8). Cada conexão é aberta na rede escolhida
  (`Network.openConnection`), então um pedido só de Wi-Fi nunca cai para o 4G.
- **Segredos fora do repositório**: `.env` e `.secrets/` ficam fora do Git (ver `.gitignore`); o CI não recebe
  segredos (usa uma URL fictícia e gera o release SEM assinatura, só para pegar problemas de R8/minify).
- **Ferramentas fixadas**: wrangler pelo `package-lock.json` (`npm ci`; scripts de instalação aprovados só para
  workerd e esbuild) e dependências Python fixadas no `requirements.txt`.
- **Drive**: Service Account só leitura; o Worker renova o token em 401, tem tempo limite nas chamadas e traduz os
  erros (404 → 404, cota/limite de taxa → 503 com `Retry-After`).
- **Bancos da região abertos somente leitura.** O app nunca escreve neles.
- **Fotos** ficam na galeria (`Pictures/sHub`); só os metadados sobem.

## Pendências conhecidas

- **Origem/licença das imagens (decisões do usuário de 13 e 15/11/2026):** o operador autorizou recortes de satélite
  Google/Esri para uso operacional interno da equipe de campo (CLAUDE.md). Os termos desses provedores não foram
  revisados (`config/fontes.toml`, `conferida = false`): a responsabilidade é do operador. Antes de qualquer
  distribuição fora da equipe ou adoção oficial: revisar os termos ou republicar sem esses pacotes (o app apaga o que
  sai do manifesto) e remover do Drive e do Worker (rotas `/tiles`) as imagens sem licença.
- **Rotas `/tiles` e `/pmtiles` do Worker** (apelidos, mesmos mosaicos) servem mosaicos fora de qualquer manifesto,
  com cache público e CORS aberto; o app não as usa. Na lista P0 da avaliação de 15/11/2026, para decidir com o usuário (fechar ou proteger).

Contexto: laboratório regional (só RO, Drive + Worker; ver PLAN.md, "Fase atual"). As pendências abaixo são
aceitas nesta fase e devem ser resolvidas na distribuição oficial, que terá outra origem e outra entrega.

- Os pacotes ficam sem criptografia no armazenamento privado do app. Isso protege contra outros apps, mas não
  contra um aparelho com root. Criptografar (SQLCipher) custaria desempenho no mapa; reavaliar se a política da empresa exigir.
- **Dados abertos a quem tiver o app:** qualquer um que conheça a URL do Worker baixa a rede e a base de clientes
  (nome, CDC, medidor e coordenada de cerca de 89 mil UCs de RO), e não há como bloquear um aparelho perdido. Risco de
  LGPD e de relação com a distribuidora. Na lista P0 da avaliação de 15/11/2026 (token por aparelho ou Cloudflare
  Access; enquanto isso, pseudonimizar o nome do cliente no pacote do laboratório).
- Chave de assinatura dos manifestos sem senha no PC de desenvolvimento; a troca de chave já é possível (o app aceita
  duas), mas a chave em si ainda não está protegida por senha nem por hardware.
- Publicação do pacote base: janela de segundos entre a troca de nomes e o manifesto novo (o app recusa pelo
  SHA-256 e tenta de novo). O APK fica no mesmo ID de propósito (link compartilhado). Ver OPERATIONS §1.2.
- Sem limite de requisições no Worker: downloads repetidos consomem a cota do Drive da Service Account.
