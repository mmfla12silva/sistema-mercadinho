#!/bin/sh
# Alerta se não há backup OK dentro do limite (padrão 26 h: RPO de 24 h + folga). Útil como sonda de monitoramento.
set -u
BACKUP_DIR="${BACKUP_DIR:-/backups}"
LIMITE_H="${BACKUP_LIMITE_IDADE_HORAS:-26}"
ultimo="$(ls -1t "$BACKUP_DIR"/mercadinho-*.tar.enc 2>/dev/null | head -n 1)"
if [ -z "$ultimo" ]; then motivo="nenhum backup encontrado"
elif [ -n "$(find "$ultimo" -mmin +$((LIMITE_H * 60)))" ]; then motivo="último backup com mais de ${LIMITE_H}h"
else echo "backups em dia: $(basename "$ultimo")"; exit 0; fi
echo "ALERTA: $motivo" >&2
if [ -n "${BACKUP_ALERTA_WEBHOOK:-}" ]; then
  wget -q -T 10 -O /dev/null --header 'Content-Type: application/json' \
    --post-data "{\"text\":\"Backup Mercadinho: $motivo\"}" "$BACKUP_ALERTA_WEBHOOK" || true
fi
exit 1
