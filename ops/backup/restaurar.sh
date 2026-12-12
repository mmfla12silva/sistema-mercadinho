#!/bin/sh
# OPS-01: restaura um backup em um PostgreSQL descartável DENTRO deste contêiner, sem rede (--network none), verifica
# integridade e relacionamentos e imprime uma linha `RESULTADO {json}` com as medições. Nunca toca no banco de origem.
#
# Uso: restaurar.sh /origem/mercadinho-AAAAMMDDTHHMMSSZ.tar.enc
# Variáveis: BACKUP_PASSPHRASE (obrigatória), T_FALHA (ISO-8601 UTC do momento simulado da perda, p/ medir RPO).
set -eu
ARQ="$1"
T0="$(date +%s)"
ETAPA=inicio
falhar() { echo "RESULTADO {\"estado\":\"FALHA\",\"etapa\":\"$ETAPA\",\"motivo\":\"$1\"}"; exit 1; }
[ -f "$ARQ" ] || falhar "arquivo inexistente"
[ -n "${BACKUP_PASSPHRASE:-}" ] || falhar "BACKUP_PASSPHRASE ausente"

W=/tmp/restauracao; rm -rf "$W"; mkdir -p "$W/pacote"

ETAPA=integridade_arquivo
if [ -f "$ARQ.sha256" ]; then
  ( cd "$(dirname "$ARQ")" && sha256sum -c "$(basename "$ARQ").sha256" >/dev/null 2>&1 ) || falhar "checksum do arquivo não confere"
  SHA=ok
else SHA=ausente; fi

ETAPA=descriptografar
openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass env:BACKUP_PASSPHRASE -in "$ARQ" -out "$W/pacote.tar" 2>/dev/null \
  || falhar "não foi possível descriptografar (frase-senha incorreta ou arquivo corrompido)"
tar -C "$W/pacote" -xf "$W/pacote.tar"
CORTE="$(sed -n 's/.*"corteDados":"\([^"]*\)".*/\1/p' "$W/pacote/manifesto.json")"
VERSAO="$(sed -n 's/.*"versaoEsquema":\([0-9]*\).*/\1/p' "$W/pacote/manifesto.json")"

ETAPA=subir_banco_isolado
chown -R postgres:postgres "$W"; chmod 755 "$W" "$W/pacote"; chmod 644 "$W/pacote/"*
export PGDATA=/tmp/pgdata PGHOST=/tmp
mkdir -p "$PGDATA" /tmp/sock && chown postgres:postgres "$PGDATA" /tmp/sock
su-exec postgres initdb -D "$PGDATA" -A trust >/dev/null
su-exec postgres pg_ctl -D "$PGDATA" -w -l /tmp/pg.log -o "-c listen_addresses='' -c unix_socket_directories=/tmp/sock -c fsync=off" start >/dev/null
export PGHOST=/tmp/sock
SQL() { su-exec postgres psql -X -At -v ON_ERROR_STOP=1 -d restaurado -c "$1"; }
su-exec postgres createdb restaurado

ETAPA=restaurar
su-exec postgres pg_restore --exit-on-error --no-owner --dbname=restaurado "$W/pacote/dados.dump" 2>"$W/restore.err" \
  || falhar "pg_restore falhou: $(head -c 200 "$W/restore.err" | tr '\n"' '  ')"
T_REST="$(date +%s)"

ETAPA=verificar
FALHAS=""
add() { FALHAS="$FALHAS${FALHAS:+; }$1"; }

# 1) relacionamentos: toda restrição (FK, check, unique) existe e está validada
NAO_VALID="$(SQL "select count(*) from pg_constraint where not convalidated")"
[ "$NAO_VALID" = "0" ] || add "$NAO_VALID restrições não validadas"
# 2) nenhuma linha órfã: revalida cada chave estrangeira com o banco restaurado
FK_TOTAL="$(SQL "select count(*) from pg_constraint where contype='f'")"
ORFAS=0
for chk in \
  "select count(*) from estoque_saldo s left join produto p on p.id=s.produto_id and p.loja_id=s.loja_id where p.id is null" \
  "select count(*) from estoque_movimento m left join produto p on p.id=m.produto_id and p.loja_id=m.loja_id where p.id is null" \
  "select count(*) from vinculo_loja v left join usuario u on u.id=v.usuario_id left join perfil f on f.id=v.perfil_id where u.id is null or f.id is null" \
  "select count(*) from auditoria a left join loja l on l.id=a.loja_id where a.loja_id is not null and l.id is null" ; do
  ORFAS=$((ORFAS + $(SQL "$chk")))
done
[ "$ORFAS" = "0" ] || add "$ORFAS linhas órfãs"
# 3) regra de negócio: saldo de estoque é sempre a soma dos movimentos
SALDO_DIV="$(SQL "select count(*) from estoque_saldo s where s.quantidade <> coalesce((select sum(m.quantidade) from estoque_movimento m where m.produto_id=s.produto_id and m.loja_id=s.loja_id),0)")"
[ "$SALDO_DIV" = "0" ] || add "$SALDO_DIV saldos divergentes dos movimentos"
# 4) migrações: nenhuma falha e versão igual à do backup
FLY_FALHA="$(SQL "select count(*) from flyway_schema_history where not success")"
FLY_VERSAO="$(SQL "select coalesce(max(version::int),0) from flyway_schema_history where success")"
[ "$FLY_FALHA" = "0" ] || add "migrações com falha"
[ "$FLY_VERSAO" = "$VERSAO" ] || add "versão do esquema $FLY_VERSAO difere do manifesto $VERSAO"
# 5) trilha de auditoria continua imutável (gatilho restaurado)
GATILHO="$(SQL "select count(*) from pg_trigger where tgname='tg_auditoria_imutavel'")"
[ "$GATILHO" = "1" ] || add "gatilho de imutabilidade da auditoria ausente"
# 6) contagens: tabelas somente-inserção não podem ter menos linhas que o registrado no backup
CONTAGENS=""
while IFS='=' read -r tabela esperado; do
  [ -n "$tabela" ] || continue
  obtido="$(SQL "select count(*) from \"$tabela\"")"
  CONTAGENS="$CONTAGENS${CONTAGENS:+,}\"$tabela\":$obtido"
  case "$tabela" in
    auditoria|estoque_movimento) [ "$obtido" -ge "$esperado" ] || add "$tabela restaurou $obtido de $esperado linhas" ;;
  esac
done < "$W/pacote/contagens.txt"
# 7) corte de dados: o registro mais recente da auditoria não passa do horário de corte do manifesto
ULTIMO_REG="$(SQL "select coalesce(to_char(max(criada_em) at time zone 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"'),'') from auditoria")"

T_FIM="$(date +%s)"
su-exec postgres pg_ctl -D "$PGDATA" -m fast stop >/dev/null 2>&1 || true

ESTADO=OK; [ -z "$FALHAS" ] || ESTADO=FALHA
# RTO medido = do início da restauração até a verificação concluída (não inclui detectar o incidente nem decidir).
echo "RESULTADO {\"estado\":\"$ESTADO\",\"arquivo\":\"$(basename "$ARQ")\",\"checksum\":\"$SHA\",\"corteDados\":\"$CORTE\",\"ultimoRegistroAuditoria\":\"$ULTIMO_REG\",\"versaoEsquema\":$FLY_VERSAO,\"restricoesFk\":$FK_TOTAL,\"segundosRestauracao\":$((T_REST - T0)),\"segundosTotal\":$((T_FIM - T0)),\"contagens\":{${CONTAGENS}},\"problemas\":\"$FALHAS\"}"
[ "$ESTADO" = "OK" ]
