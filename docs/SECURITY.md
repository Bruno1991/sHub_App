# Segurança

## O que é protegido

| Ativo | Ameaça | Controle |
|---|---|---|
| Base de clientes e rede (dados da distribuidora) | download por quem não é da equipe | Drive privado, acessível só pela Service Account do Worker; Worker só entrega a aparelhos ativados |
| Integridade dos dados no celular | arquivo trocado no caminho ou no Drive | manifesto assinado (ECDSA P-256) verificado com a chave pública embutida no app; SHA-256 de cada arquivo |
| Atualização do app | APK malicioso | manifesto do app assinado + SHA-256; o Android exige a mesma assinatura de release |
| Identidade do aparelho | uso do convite por outro aparelho | convite de uso único; chave EC gerada no Android Keystore (não exportável); toda requisição assinada (método, caminho, horário, ID, SHA-256 do corpo) |
| Aparelho perdido | acesso contínuo | `tools/shub.py revoke <deviceId>` bloqueia na hora |
| Dados de campo | perda ou cópia | ficam no armazenamento privado do app; backup e transferência entre aparelhos desativados |

## Decisões

- **Sem login.** O aparelho é a credencial: convite de uso único + chave no Keystore.
- **Só HTTPS, só CAs do sistema** (`network_security_config`); CAs instaladas pelo usuário não são aceitas.
- **Só Wi-Fi sem cobrança**; dados móveis nunca são usados, nem por engano.
- **Segredos fora do repositório**: `.env` e `.secrets/` ficam fora do Git (ver `.gitignore`); o CI não recebe
  segredos (usa uma URL fictícia e não gera release).
- **Bancos da região abertos somente leitura.** O app nunca escreve neles.
- **Fotos** ficam na galeria (`Pictures/sHub`); só os metadados sobem.

## Pendências conhecidas

- Os pacotes ficam sem criptografia no armazenamento privado do app. Isso protege contra outros apps, mas não
  contra um aparelho com root. Criptografar (SQLCipher) custaria desempenho no mapa; reavaliar se a política da empresa exigir.
- Não há expiração automática de aparelhos ativados: revogar manualmente quem sair da equipe.
