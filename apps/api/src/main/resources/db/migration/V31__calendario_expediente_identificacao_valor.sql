-- CFG-01: calendário de expediente da loja (feriados municipais e dias da semana sem expediente) e identificação
-- obrigatória por valor. Domingo e feriados nacionais continuam valendo sem cadastro (CalendarioExpediente).
-- Mudanças valem para vencimentos futuros; títulos já emitidos preservam a data gravada.
create table loja_dia_sem_expediente (
    loja_id        uuid         not null references loja (id),
    data           date         not null,
    descricao      varchar(80)  not null,
    atualizado_em  timestamptz  not null default now(),
    atualizado_por uuid         not null references usuario (id),
    primary key (loja_id, data)
);

-- Dia da semana ISO (1 = segunda ... 6 = sábado). O domingo já é dia sem expediente, e a loja mantém ao menos um dia aberto.
create table loja_semana_sem_expediente (
    loja_id        uuid        not null references loja (id),
    dia_semana     smallint    not null check (dia_semana between 1 and 6),
    atualizado_em  timestamptz not null default now(),
    atualizado_por uuid        not null references usuario (id),
    primary key (loja_id, dia_semana)
);

-- Sem linha: a identificação é opcional fora do fiado (padrão aprovado). Com linha: venda de total igual ou acima do
-- valor exige cliente identificado e com cadastro válido.
create table loja_politica_identificacao (
    loja_id        uuid          primary key references loja (id),
    valor_minimo   numeric(14,2) not null check (valor_minimo > 0),
    atualizada_em  timestamptz   not null default now(),
    atualizada_por uuid          not null references usuario (id)
);
