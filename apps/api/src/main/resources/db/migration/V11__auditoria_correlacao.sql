-- OPS-01: liga cada registro de auditoria à requisição que o originou (mesmo identificador dos logs estruturados).
-- A coluna é nullable porque registros anteriores e rotinas internas (ex.: bootstrap) não têm requisição.
-- ALTER TABLE não dispara o gatilho de imutabilidade (que cobre apenas UPDATE e DELETE de linhas).
alter table auditoria add column requisicao_id varchar(64);

create index ix_auditoria_loja_operador on auditoria (loja_id, operador_id, criada_em desc);
create index ix_auditoria_loja_acao on auditoria (loja_id, acao, criada_em desc);
create index ix_auditoria_requisicao on auditoria (requisicao_id) where requisicao_id is not null;
