# Segurança

## O que é protegido

| Ativo | Ameaça | Controle |
|---|---|---|
| Base de clientes e rede (dados da distribuidora) | download por quem não é da equipe | **fase de testes (2.2.0 / Worker v5): sem controle de acesso.** O Drive continua privado (só a Service Account lê), mas o Worker entrega a qualquer app que pedir. O controle é o dono da pasta `energisa-data` decidir com quem compartilha o link do APK. |
| Integridade dos dados no celular | arquivo trocado no caminho ou no Drive | manifesto assinado (ECDSA P-256) verificado com a chave pública embutida no app; SHA-256 de cada arquivo |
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
  segredos (usa uma URL fictícia e não gera release).
- **Bancos da região abertos somente leitura.** O app nunca escreve neles.
- **Fotos** ficam na galeria (`Pictures/sHub`); só os metadados sobem.

## Pendências conhecidas

- **Origem/licença das imagens sem trava (decisão do usuário, 13/11/2026, para testes de qualidade e validação da base
  de dados):** sem a verificação de `SATELLITE_ORIGINS`, o pipeline aceita satélite de qualquer origem. Imagem de mapas
  comerciais (Google Maps, Esri etc.) baixada em massa e copiada para os celulares não tem licença para esse uso; a
  responsabilidade passa a ser do operador. Antes de qualquer distribuição fora do laboratório ou adoção oficial:
  restaurar a trava (`SATELLITE_ORIGINS` com só as origens licenciadas), republicar sem esses pacotes (o app apaga o que
  sai do manifesto) e remover do Drive e do Worker (rotas `/tiles`) as imagens sem licença.

Contexto: laboratório regional (só RO, Drive + Worker; ver PLAN.md, "Fase atual"). As pendências abaixo são
aceitas nesta fase e devem ser resolvidas na distribuição oficial, que terá outra origem e outra entrega.

- Os pacotes ficam sem criptografia no armazenamento privado do app. Isso protege contra outros apps, mas não
  contra um aparelho com root. Criptografar (SQLCipher) custaria desempenho no mapa; reavaliar se a política da empresa exigir.
- **Dados abertos a quem tiver o app:** qualquer um que conheça a URL do Worker baixa a rede e a base de clientes,
  e não há como bloquear um aparelho perdido. Resolver antes de distribuir fora da equipe de testes.
- Publicação do pacote base: janela de segundos entre a troca de nomes e o manifesto novo (o app recusa pelo
  SHA-256 e tenta de novo). O APK fica no mesmo ID de propósito (link compartilhado). Ver OPERATIONS §1.2.
- Sem limite de requisições no Worker: downloads repetidos consomem a cota do Drive da Service Account.
