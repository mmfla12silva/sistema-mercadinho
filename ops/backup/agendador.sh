#!/bin/sh
# Executa o backup a cada BACKUP_INTERVALO_HORAS (padrão 24 = meta de RPO do piloto) e confere se o último backup
# bem-sucedido continua recente. Falha de backup não derruba o agendador: tenta de novo no próximo ciclo.
set -u
INTERVALO="${BACKUP_INTERVALO_HORAS:-24}"
while true; do
  sh /ops/backup.sh || echo "ciclo de backup falhou; novo ciclo em ${INTERVALO}h" >&2
  sh /ops/verificar.sh || true
  sleep $((INTERVALO * 3600))
done
