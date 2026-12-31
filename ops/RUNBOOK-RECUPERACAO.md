# Runbook de backup e restauração (OPS-01)

Cobre o PostgreSQL do piloto (única fonte de verdade: vendas, estoque, caixa, financeiro e a trilha de auditoria).
Arquivos operacionais: o sistema ainda não guarda arquivos fora do banco; o backup já inclui um diretório opcional
(`BACKUP_ARQUIVOS_DIR`) para quando existirem (ex.: anexos, documentos fiscais).

**Metas propostas, a validar com a operação:** RPO ≤ 24 h (perda máxima de dados) e RTO ≤ 4 h (tempo de recuperação).

## Como funciona

| Item | Decisão |
|---|---|
| Frequência | A cada 24 h (`BACKUP_INTERVALO_HORAS`), pelo serviço `backup` do Compose (perfil `ops`). O intervalo é o RPO de pior caso: reduza-o para melhorar o RPO. |
| Conteúdo | `pg_dump` em formato custom + contagens por tabela + manifesto (corte de dados, versão do esquema) |
| Criptografia | AES-256-CBC com chave derivada por PBKDF2 (600 mil iterações) da `BACKUP_PASSPHRASE` (16+ caracteres). A frase não fica no Git, na imagem nem no volume. |
| Integridade | SHA-256 do arquivo cifrado, conferido na cópia e antes de restaurar |
| Cópia isolada | Segundo volume (`mercadinho-backups-copia`). **Em produção, aponte para outro disco, host ou bucket** com credencial de escrita separada da credencial de leitura do servidor da loja. |
| Retenção | 14 dias no primário, 30 dias na cópia (`BACKUP_RETENCAO_DIAS`, `BACKUP_COPIA_RETENCAO_DIAS`) |
| Acesso restrito | Arquivos `600` e diretórios `700`; o contêiner usa só o usuário de banco da aplicação. Quem lê backups precisa também da frase-senha. |
| Alertas | Falha grava `ultimo-status.json` com `"estado":"FALHA"`, escreve `ALERTA` no log e, se `BACKUP_ALERTA_WEBHOOK` estiver definido, envia um POST. `verificar.sh` alerta também se o último backup OK tiver mais de 26 h (backup parado). |

## Ativar

1. No `.env` (fora do Git): `BACKUP_PASSPHRASE=<16+ caracteres>` e, opcionalmente, `BACKUP_ALERTA_WEBHOOK`.
2. **Guarde a frase-senha em cofre fora do servidor.** Sem ela nenhum backup pode ser restaurado.
3. `docker compose --profile ops up -d --build backup` (faz um backup imediato e depois um por intervalo).
4. Acompanhe: `docker compose logs backup` e `docker compose --profile ops run --rm --no-deps --entrypoint sh backup /ops/verificar.sh`.

Rotação da frase-senha: gere backups novos com a frase nova e mantenha a antiga até a retenção dos antigos expirar.

## Restaurar (incidente real)

1. **Decida e registre** o horário da perda e o motivo. Pare a API (`docker compose stop api`) para não gravar sobre dados suspeitos.
2. Escolha o backup mais recente íntegro (cópia isolada se o primário foi perdido):
   `docker run --rm -v sistema-mercadinho_mercadinho-backups-copia:/o:ro alpine ls -1t /o`
3. **Ensaie antes de substituir:** restaure em ambiente isolado e confira o resultado `OK`:
   `docker compose --profile ops build backup`, depois
   `docker run --rm --network none -v <volume-da-copia>:/origem:ro -e BACKUP_PASSPHRASE mercadinho-backup:local sh /ops/restaurar.sh /origem/<arquivo>.tar.enc`
4. Restaure no banco definitivo (vazio) a partir do mesmo arquivo: descriptografe e use `pg_restore`
   (`openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass env:BACKUP_PASSPHRASE -in <arquivo> | tar -x`,
   depois `pg_restore --no-owner -d mercadinho dados.dump`). Suba a API e confirme `/api/v1/saude`.
5. **Dados entre o corte do backup e a perda são perdidos** (esse é o RPO). Liste-os com a operação: vendas e recebimentos
   feitos nesse intervalo precisam ser relançados com conferência de caixa e estoque.
6. Registre o incidente: horário da perda, backup usado, RPO e RTO reais, decisões.

## Ensaio de restauração (obrigatório antes do piloto e depois de cada mudança de esquema ou de infraestrutura)

```powershell
./ops/ensaio-restauracao.ps1 -Ambiente 'homologação'
```

O script gera um backup, restaura a **cópia isolada** num PostgreSQL descartável **sem rede**, verifica e registra o
resultado em [registro-restauracoes.md](registro-restauracoes.md). Verificações:

- checksum do arquivo e descriptografia;
- `pg_restore` sem erro e todas as restrições (chaves estrangeiras, checks, únicos) validadas;
- nenhuma linha órfã nas relações principais;
- regra de negócio: saldo de estoque igual à soma dos movimentos;
- migrações Flyway sem falha e versão igual à do manifesto;
- gatilho de imutabilidade da auditoria presente e tabelas somente-inserção sem perda de linhas;
- **RPO** medido = corte de dados do backup até a perda simulada; **RTO** medido = restauração + verificação (não inclui
  detectar o incidente nem aprovar a decisão: some esse tempo ao estimar o RTO real da operação).

Use `-UsarUltimoBackup` para restaurar um backup já existente (mede o RPO real, não o do backup recém-gerado).

## Pendências para fechar o card

- Executar o ensaio **em homologação** e registrar a linha com `-Ambiente 'homologação'` (o registro atual é local).
- Definir com a operação as metas finais de RPO e RTO, o destino real da cópia isolada e o canal do alerta.
- Revisar a retenção contra a política da loja e a LGPD (backups contêm dados pessoais de clientes e fiado). Depois de **restaurar**, reaplique as anonimizações feitas após o corte do backup (a tabela `solicitacao_titular` volta junto e não as contém): ver [docs/privacidade-seguranca.md](../docs/privacidade-seguranca.md), seção 2.

## Instalação local (aplicativo Desktop com a API embutida)

Tudo em **Sistema > Backup e restauração**. Não usa o Compose.

- **Configurar:** escolha a pasta (pendrive, outro disco ou pasta sincronizada com a nuvem) e uma frase de 16 caracteres ou mais. Anote a frase fora do computador: sem ela, e sem o computador original, a cópia não abre.
- **Quando roda:** antes de a API subir depois de uma atualização, uma vez por dia com o sistema aberto e pelo botão. Ficam as 7 cópias mais novas e tudo dos últimos 30 dias.
- **Arquivo:** `mercadinho-<data UTC>.mbk`, o `pg_dump` cifrado e autenticado (AES-256-GCM, chave por scrypt), com as contagens por tabela.
- **Restaurar:** informe o arquivo, a frase e a senha do usuário `postgres`. A cópia vai para um banco novo `mercadinho_restaurado_<data>`, as contagens são conferidas e o sistema só passa a usá-lo se você confirmar. Nenhum banco é apagado.
- **Computador novo:** instale o PostgreSQL e o aplicativo, faça a primeira configuração e restaure a cópia.
- **O que se perde:** o que foi registrado depois da cópia. Confira caixa e estoque e relance.
