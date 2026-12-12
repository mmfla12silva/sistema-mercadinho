# Imagem de backup/restauração (OPS-01): cliente PostgreSQL 16 + openssl, com os scripts embutidos.
FROM postgres:16-alpine
RUN apk add --no-cache openssl
COPY *.sh /ops/
RUN chmod +x /ops/*.sh
ENTRYPOINT ["sh", "/ops/agendador.sh"]
