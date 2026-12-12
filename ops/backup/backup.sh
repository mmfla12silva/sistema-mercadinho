#!/bin/sh
# OPS-01: backup criptografado do PostgreSQL (e de arquivos operacionais, se houver), com cópia isolada,
# retenção e alerta de falha. Roda dentro do contêiner `backup` (imagem postgres:16-alpine).
#
# Variáveis: PGHOST PGPORT PGUSER PGPASSWORD PGDATABASE (conexão), BACKUP_PASSPHRASE (mín. 16 caracteres, obrigatória),
# BACKUP_DIR (padrão /backups), BACKUP_COPIA_DIR (cópia isolada, padrão /copia), BACKUP_RETENCAO_DIAS (padrão 14),
# BACKUP_COPIA_RETENCAO_DIAS (padrão 30), BACKUP_ARQUIVOS_DIR (opcional: arquivos operacionais a incluir),
# BACKUP_ALERTA_WEBHOOK (opcional: URL que recebe POST em caso de falha; nunca versionar).
set -eu
umask 077

BACKUP_DIR="${BACKUP_DIR:-/backups}"
COPIA_DIR="${BACKUP_COPIA_DIR:-/copia}"
RETENCAO="${BACKUP_RETENCAO_DIAS:-14}"
RETENCAO_COPIA="${BACKUP_COPIA_RETENCAO_DIAS:-30}"
DB="${PGDATABASE:-mercadinho}"
AGORA="$(date -u +%Y%m%dT%H%M%SZ)"
INICIO_ISO="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
BASE="mercadinho-$AGORA"

alertar() {
  # Falha nunca é silenciosa: grava o status, escreve no log e, se configurado, avisa o webhook.
  msg="$1"
  printf '{"estado":"FALHA","quando":"%s","motivo":"%s"}\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$msg" > "$BACKUP_DIR/ultimo-status.json" 2>/dev/null || true
  echo "ALERTA backup falhou: $msg" >&2
  if [ -n "${BACKUP_ALERTA_WEBHOOK:-}" ]; then
    wget -q -T 10 -O /dev/null --header 'Content-Type: application/json' \
      --post-data "{\"text\":\"Backup Mercadinho FALHOU: $msg\"}" "$BACKUP_ALERTA_WEBHOOK" || echo "alerta: webhook indisponível" >&2
  fi
}
trap 'rc=$?; if [ $rc -ne 0 ]; then alertar "erro $rc na etapa ${ETAPA:-desconhecida}"; fi' EXIT

ETAPA=validacao
[ -n "${BACKUP_PASSPHRASE:-}" ] && [ "${#BACKUP_PASSPHRASE}" -ge 16 ] || { echo "BACKUP_PASSPHRASE ausente ou com menos de 16 caracteres" >&2; exit 2; }
mkdir -p "$BACKUP_DIR" "$COPIA_DIR"
chmod 700 "$BACKUP_DIR" "$COPIA_DIR" 2>/dev/null || true

ETAPA=dump
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"; rc=$?; if [ $rc -ne 0 ]; then alertar "erro $rc na etapa ${ETAPA:-desconhecida}"; fi' EXIT
pg_dump --format=custom --no-owner --no-privileges --dbname="$DB" --file="$TMP/dados.dump"

ETAPA=contagens
# Contagens por tabela no momento do backup: servem de referência para a verificação de integridade na restauração.
: > "$TMP/contagens.txt"
for t in $(psql -At -d "$DB" -c "select tablename from pg_tables where schemaname='public' order by 1"); do
  printf '%s=%s\n' "$t" "$(psql -At -d "$DB" -c "select count(*) from \"$t\"")" >> "$TMP/contagens.txt"
done
VERSAO_ESQUEMA="$(psql -At -d "$DB" -c "select coalesce(max(version::int),0) from flyway_schema_history where success")"

ETAPA=empacotar
mkdir "$TMP/pacote"
mv "$TMP/dados.dump" "$TMP/pacote/dados.dump"
cp "$TMP/contagens.txt" "$TMP/pacote/contagens.txt"
if [ -n "${BACKUP_ARQUIVOS_DIR:-}" ] && [ -d "$BACKUP_ARQUIVOS_DIR" ]; then
  tar -C "$BACKUP_ARQUIVOS_DIR" -czf "$TMP/pacote/arquivos.tar.gz" .
fi
FIM_ISO="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
cat > "$TMP/pacote/manifesto.json" <<JSON
{"banco":"$DB","corteDados":"$INICIO_ISO","fimBackup":"$FIM_ISO","versaoEsquema":$VERSAO_ESQUEMA,"formato":"pg_dump-custom"}
JSON
tar -C "$TMP/pacote" -cf "$TMP/pacote.tar" .

ETAPA=criptografar
# AES-256 com chave derivada da frase-senha (PBKDF2, 600 mil iterações). A frase NÃO fica no repositório nem no volume.
openssl enc -aes-256-cbc -salt -pbkdf2 -iter 600000 -pass env:BACKUP_PASSPHRASE -in "$TMP/pacote.tar" -out "$BACKUP_DIR/$BASE.tar.enc"
( cd "$BACKUP_DIR" && sha256sum "$BASE.tar.enc" > "$BASE.tar.enc.sha256" )

ETAPA=copia_isolada
cp "$BACKUP_DIR/$BASE.tar.enc" "$BACKUP_DIR/$BASE.tar.enc.sha256" "$COPIA_DIR/"
( cd "$COPIA_DIR" && sha256sum -c "$BASE.tar.enc.sha256" > /dev/null )

ETAPA=retencao
find "$BACKUP_DIR" -maxdepth 1 -type f -name 'mercadinho-*' -mtime +"$RETENCAO" -delete
find "$COPIA_DIR" -maxdepth 1 -type f -name 'mercadinho-*' -mtime +"$RETENCAO_COPIA" -delete

ETAPA=status
TAMANHO="$(wc -c < "$BACKUP_DIR/$BASE.tar.enc")"
printf '{"estado":"OK","arquivo":"%s.tar.enc","corteDados":"%s","fimBackup":"%s","bytes":%s,"versaoEsquema":%s}\n' \
  "$BASE" "$INICIO_ISO" "$FIM_ISO" "$TAMANHO" "$VERSAO_ESQUEMA" > "$BACKUP_DIR/ultimo-status.json"
echo "backup ok: $BASE.tar.enc ($TAMANHO bytes) corte=$INICIO_ISO"
