-- SEC-01: prazos de privacidade, aviso e encarregado parametrizáveis por loja; anonimização de operadores.
-- Sem linha para a loja, valem os padrões de application.yml (provisórios até a loja validar com contador e jurídico).
create table loja_politica_privacidade (
    loja_id                    uuid primary key references loja (id),
    versao                     integer      not null default 1,
    prazo_solicitacao_dias     integer      not null check (prazo_solicitacao_dias between 1 and 60),
    sessao_retencao_dias       integer      not null check (sessao_retencao_dias between 1 and 365),
    cliente_sem_movimento_meses integer     not null check (cliente_sem_movimento_meses between 12 and 240),
    operador_revogado_meses    integer      not null check (operador_revogado_meses between 1 and 120),
    encarregado_nome           varchar(120),
    encarregado_contato        varchar(200),
    aviso_privacidade          text         check (aviso_privacidade is null or char_length(aviso_privacidade) <= 4000),
    atualizada_em              timestamptz  not null default now(),
    atualizada_por             uuid         references usuario (id)
);

alter table usuario add column anonimizado_em timestamptz;
