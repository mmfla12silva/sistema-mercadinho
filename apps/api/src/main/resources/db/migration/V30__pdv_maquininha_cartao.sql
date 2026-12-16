-- PDV-05: integração do PDV com a maquininha de cartão. A tentativa de cobrança é gravada ANTES de falar com o
-- provedor e nunca é apagada: timeout, reinício ou retorno duplicado voltam a consultar a mesma tentativa em vez de
-- cobrar de novo. Nada aqui guarda PAN, CVV, trilha ou segredo: só bandeira e os quatro últimos dígitos.
--
-- Status:
--   INICIADA   enviada ao terminal, sem desfecho (também é o que sobra se a API reiniciar no meio);
--   PENDENTE   o provedor não respondeu e a consulta não esclareceu: segue visível para conciliação (FIN-02, #29);
--   APROVADA / RECUSADA / CANCELADA   desfechos do terminal;
--   ESTORNADA  todo o valor aprovado foi estornado depois da venda (estornos parciais mantêm APROVADA).
create table cartao_transacao (
    id                  uuid primary key,
    loja_id             uuid          not null references loja (id),
    turno_id            uuid          not null references turno_caixa (id),
    terminal            varchar(40)   not null,
    operador_id         uuid          not null references usuario (id),
    chave_operacao      varchar(80)   not null,
    impressao           varchar(120)  not null,
    correlacao          varchar(80)   not null,
    provedor            varchar(40)   not null,
    meio                varchar(15)   not null check (meio in ('CARTAO_DEBITO', 'CARTAO_CREDITO')),
    valor               numeric(14,2) not null check (valor > 0),
    parcelas            integer       not null default 1 check (parcelas between 1 and 24),
    status              varchar(10)   not null
        check (status in ('INICIADA', 'PENDENTE', 'APROVADA', 'RECUSADA', 'CANCELADA', 'ESTORNADA')),
    referencia_provedor varchar(80),
    bandeira            varchar(20),
    ultimos_digitos     char(4) check (ultimos_digitos ~ '^[0-9]{4}$'),
    motivo              varchar(300),
    resolucao_manual    boolean       not null default false,
    valor_estornado     numeric(14,2) not null default 0 check (valor_estornado >= 0 and valor_estornado <= valor),
    venda_id            uuid references venda (id),
    criada_em           timestamptz   not null default now(),
    atualizada_em       timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    unique (correlacao),
    check (meio = 'CARTAO_CREDITO' or parcelas = 1),
    check (status not in ('APROVADA', 'ESTORNADA') or referencia_provedor is not null),
    check (venda_id is null or status in ('APROVADA', 'ESTORNADA'))
);
create index ix_cartao_transacao_terminal on cartao_transacao (loja_id, terminal, status);
create index ix_cartao_transacao_turno on cartao_transacao (turno_id, criada_em);
-- A mesma transação do provedor existe uma só vez por loja e meio, e uma aprovação pertence a uma só venda.
create unique index ux_cartao_transacao_referencia on cartao_transacao (loja_id, meio, lower(referencia_provedor))
    where referencia_provedor is not null;
create unique index ux_cartao_transacao_venda on cartao_transacao (venda_id) where venda_id is not null;

-- Trilha imutável: cada passo (início, consulta, retorno, cancelamento, estorno, resolução manual) vira uma linha.
create table cartao_transacao_evento (
    id            uuid primary key,
    loja_id       uuid         not null references loja (id),
    transacao_id  uuid         not null,
    tipo          varchar(24)  not null check (tipo in ('INICIO', 'RETORNO', 'CONSULTA', 'CANCELAMENTO', 'ESTORNO',
                                                         'RESOLUCAO_MANUAL', 'VINCULO_VENDA')),
    status        varchar(10)  not null,
    valor         numeric(14,2),
    chave_operacao varchar(80),
    operador_id   uuid         references usuario (id),
    devolucao_id  uuid,
    referencia    varchar(80),
    detalhe       varchar(300),
    criado_em     timestamptz  not null default now(),
    foreign key (transacao_id, loja_id) references cartao_transacao (id, loja_id)
);
create index ix_cartao_evento_transacao on cartao_transacao_evento (transacao_id, criado_em);
-- Um estorno por chave de operação: o reenvio devolve o original sem estornar duas vezes.
create unique index ux_cartao_evento_estorno_chave on cartao_transacao_evento (transacao_id, chave_operacao)
    where tipo = 'ESTORNO' and chave_operacao is not null;

create trigger tg_cartao_evento_imutavel before update or delete on cartao_transacao_evento
    for each row execute function registro_imutavel();
