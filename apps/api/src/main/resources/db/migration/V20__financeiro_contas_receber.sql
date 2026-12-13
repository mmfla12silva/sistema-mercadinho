-- FIN-03: contas a receber e agenda de liquidação. Um título nasce de um pagamento de cartão ou Pix da venda (agenda
-- única, com bruto, taxa e líquido por parcela) ou do fiado (título ligado à venda e ao cliente). Tudo por loja.
-- Baixas são imutáveis: o estorno é um novo lançamento que referencia a baixa original. O saldo é sempre o líquido
-- da parcela menos o valor recebido (recebimentos - estornos), mantido sob bloqueio da linha do título.

-- Permissão nova: registrar recebimentos (baixas) de títulos. Gerar título de cartão ou Pix exige FINANCEIRO_GERENCIAR;
-- gerar o título do fiado, PDV_OPERAR ou FINANCEIRO_GERENCIAR; estornar reaproveita ESTORNO_APROVAR.
insert into perfil_permissao (perfil_id, permissao)
select id, 'RECEBIVEL_RECEBER' from perfil
where padrao and nome in ('Administrador', 'Gerente', 'Operador de Caixa')
on conflict do nothing;

-- Numerário: o dinheiro recebido de um título entra no turno em que é recebido (não no da venda) e o estorno desse
-- recebimento sai do turno em que é feito. Não são venda, nem devolução: o fechamento mostra a linha à parte.
-- retorno-compativel: a restrição é recriada na mesma migração com um conjunto maior de tipos; a versão anterior só grava os tipos antigos, que continuam aceitos.
alter table caixa_movimento drop constraint caixa_movimento_tipo_check;
alter table caixa_movimento add constraint caixa_movimento_tipo_check
    check (tipo in ('FUNDO_INICIAL', 'SUPRIMENTO', 'SANGRIA', 'VENDA', 'DEVOLUCAO', 'RECEBIMENTO', 'ESTORNO_RECEB'));
-- recebimentos de títulos no numerário, líquidos dos estornos feitos no mesmo turno
alter table fechamento_turno add column total_recebimentos numeric(14,2) not null default 0;

create table conta_receber_contador (
    loja_id      uuid    primary key references loja (id),
    ultimo_titulo      integer not null default 0,
    ultimo_comprovante integer not null default 0
);

create table conta_receber (
    id                 uuid primary key,
    loja_id            uuid          not null references loja (id),
    numero             integer       not null,
    origem             varchar(10)   not null check (origem in ('CARTAO', 'PIX', 'FIADO')),
    venda_id           uuid          not null,
    -- cartão e Pix: o pagamento da venda que originou o título; fiado: nulo
    venda_pagamento_id uuid references venda_pagamento (id),
    -- fiado: o cliente devedor (o cadastro de clientes é CLI-01, #34); cartão e Pix: nulo
    cliente_id         uuid,
    -- cartão e Pix: o intermediário (adquirente ou PSP) que paga a loja; fiado: nulo
    intermediario      varchar(40),
    -- fiado: prazo (15 ou 30 dias) e a data de referência do vencimento (data da venda, até a decisão da loja, #24)
    prazo_dias         smallint check (prazo_dias in (15, 30)),
    descricao          varchar(120)  not null check (length(trim(descricao)) >= 3),
    chave_operacao     varchar(80)   not null,
    impressao          varchar(64)   not null,
    valor_bruto        numeric(14,2) not null check (valor_bruto > 0),
    taxa_total         numeric(14,2) not null default 0 check (taxa_total >= 0),
    valor_liquido      numeric(14,2) not null check (valor_liquido > 0),
    criado_por         uuid          not null references usuario (id),
    criado_em          timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, numero),
    unique (loja_id, chave_operacao),
    foreign key (venda_id, loja_id) references venda (id, loja_id),
    check (valor_liquido = valor_bruto - taxa_total),
    check ((origem = 'FIADO') = (cliente_id is not null)),
    check ((origem = 'FIADO') = (venda_pagamento_id is null)),
    check ((origem = 'FIADO') = (prazo_dias is not null)),
    check ((origem <> 'FIADO') = (intermediario is not null)),
    check (origem <> 'FIADO' or taxa_total = 0)
);
-- Um pagamento gera um único título e uma venda gera no máximo um título de fiado, também sob requisições simultâneas.
create unique index ux_conta_receber_pagamento on conta_receber (loja_id, venda_pagamento_id) where venda_pagamento_id is not null;
create unique index ux_conta_receber_fiado_venda on conta_receber (loja_id, venda_id) where origem = 'FIADO';
create index ix_conta_receber_loja on conta_receber (loja_id, numero desc);
create index ix_conta_receber_cliente on conta_receber (loja_id, cliente_id) where cliente_id is not null;
create index ix_conta_receber_venda on conta_receber (venda_id);

create table conta_receber_parcela (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    conta_id       uuid          not null,
    numero         integer       not null check (numero >= 1),
    vencimento     date          not null,
    valor_bruto    numeric(14,2) not null check (valor_bruto > 0),
    taxa           numeric(14,2) not null default 0 check (taxa >= 0),
    -- líquido: o que a loja de fato recebe; o saldo é medido nele
    valor          numeric(14,2) not null check (valor > 0),
    -- recebido líquido (recebimentos - estornos); mantido na mesma transação das baixas, sob bloqueio do título
    valor_recebido numeric(14,2) not null default 0,
    unique (id, loja_id),
    unique (conta_id, numero),
    foreign key (conta_id, loja_id) references conta_receber (id, loja_id),
    check (valor = valor_bruto - taxa),
    check (valor_recebido >= 0 and valor_recebido <= valor)
);
create index ix_conta_receber_parcela_venc on conta_receber_parcela (loja_id, vencimento);

create table conta_receber_baixa (
    id                    uuid primary key,
    loja_id               uuid          not null references loja (id),
    conta_id              uuid          not null,
    parcela_id            uuid          not null,
    tipo                  varchar(12)   not null check (tipo in ('RECEBIMENTO', 'ESTORNO')),
    valor                 numeric(14,2) not null check (valor > 0),
    -- dia em que o dinheiro entrou (recebimento) ou em que o estorno foi lançado: define o fluxo realizado
    data_efetiva          date          not null,
    meio                  varchar(15)   not null
        check (meio in ('DINHEIRO', 'PIX', 'TRANSFERENCIA', 'CARTAO_DEBITO', 'CARTAO_CREDITO', 'OUTRO')),
    -- comprovante sequencial por loja: do recebimento e também do estorno
    numero_comprovante    integer       not null,
    -- NSU, autorização ou txid de Pix e cartão; única por loja e meio entre recebimentos
    referencia_externa    varchar(80),
    -- turno cujo numerário recebeu (ou devolveu) o dinheiro e o movimento correspondente
    turno_id              uuid,
    caixa_movimento_id    uuid,
    -- origem conciliada (FIN-02): a transação do extrato que confirmou este recebimento
    conciliacao_transacao_id uuid,
    observacao            varchar(200),
    chave_operacao        varchar(80)   not null,
    impressao             varchar(64)   not null,
    baixa_origem_id       uuid,
    operador_id           uuid          not null references usuario (id),
    criado_em             timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    unique (loja_id, numero_comprovante),
    foreign key (parcela_id, loja_id) references conta_receber_parcela (id, loja_id),
    foreign key (baixa_origem_id, loja_id) references conta_receber_baixa (id, loja_id),
    foreign key (turno_id, loja_id) references turno_caixa (id, loja_id),
    foreign key (caixa_movimento_id, loja_id) references caixa_movimento (id, loja_id) deferrable initially deferred,
    foreign key (conciliacao_transacao_id, loja_id) references conciliacao_transacao (id, loja_id),
    check ((tipo = 'ESTORNO') = (baixa_origem_id is not null)),
    check (tipo = 'RECEBIMENTO' or length(trim(coalesce(observacao, ''))) >= 3),
    -- dinheiro só existe com turno e movimento; outros meios nunca mexem no numerário
    check ((meio = 'DINHEIRO') = (caixa_movimento_id is not null)),
    check ((meio = 'DINHEIRO') = (turno_id is not null))
);
-- Cada baixa é estornada no máximo uma vez, inclusive sob estornos simultâneos.
create unique index ux_conta_receber_estorno on conta_receber_baixa (baixa_origem_id) where baixa_origem_id is not null;
-- A mesma transação externa de Pix ou cartão nunca é recebida duas vezes.
create unique index ux_conta_receber_baixa_ref on conta_receber_baixa (loja_id, meio, lower(referencia_externa))
    where tipo = 'RECEBIMENTO' and referencia_externa is not null;
create index ix_conta_receber_baixa_data on conta_receber_baixa (loja_id, data_efetiva);
create index ix_conta_receber_baixa_conta on conta_receber_baixa (conta_id);
create index ix_conta_receber_baixa_turno on conta_receber_baixa (turno_id) where turno_id is not null;
create index ix_conta_receber_baixa_conciliacao on conta_receber_baixa (conciliacao_transacao_id)
    where conciliacao_transacao_id is not null;

-- Divergência de liquidação: o que a loja esperava receber de uma parcela e o que chegou. Só registra o fato e a
-- decisão; o saldo da parcela só muda por baixa e estorno.
create table conta_receber_divergencia (
    id               uuid primary key,
    loja_id          uuid          not null references loja (id),
    conta_id         uuid          not null,
    parcela_id       uuid          not null,
    chave_operacao   varchar(80)   not null,
    impressao        varchar(64)   not null,
    valor_esperado   numeric(14,2) not null check (valor_esperado > 0),
    valor_recebido   numeric(14,2) not null check (valor_recebido >= 0),
    diferenca        numeric(14,2) not null check (diferenca <> 0),
    motivo           varchar(200)  not null check (length(trim(motivo)) >= 3),
    conciliacao_transacao_id uuid,
    situacao         varchar(10)   not null default 'ABERTA' check (situacao in ('ABERTA', 'RESOLVIDA')),
    resolucao        varchar(200),
    resolvida_por    uuid references usuario (id),
    resolvida_em     timestamptz,
    registrada_por   uuid          not null references usuario (id),
    criado_em        timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    foreign key (parcela_id, loja_id) references conta_receber_parcela (id, loja_id),
    foreign key (conciliacao_transacao_id, loja_id) references conciliacao_transacao (id, loja_id),
    check (diferenca = valor_recebido - valor_esperado),
    check ((situacao = 'RESOLVIDA') = (resolucao is not null and resolvida_por is not null and resolvida_em is not null))
);
create index ix_conta_receber_divergencia on conta_receber_divergencia (loja_id, situacao, criado_em desc);
create index ix_conta_receber_divergencia_conta on conta_receber_divergencia (conta_id);

create function conta_receber_baixa_imutavel() returns trigger as $$
begin
    raise exception 'A baixa de conta a receber é imutável: registre um estorno';
end;
$$ language plpgsql;
create trigger tg_conta_receber_baixa_imutavel before update or delete on conta_receber_baixa
    for each row execute function conta_receber_baixa_imutavel();

-- Parcela: nada é apagado e só o valor recebido muda (pela API, na transação da baixa).
create function conta_receber_parcela_protegida() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'A parcela de conta a receber não pode ser apagada';
    end if;
    if (new.id, new.loja_id, new.conta_id, new.numero, new.vencimento, new.valor_bruto, new.taxa, new.valor)
       is distinct from (old.id, old.loja_id, old.conta_id, old.numero, old.vencimento, old.valor_bruto, old.taxa, old.valor) then
        raise exception 'Vencimento e valores da parcela não podem ser alterados';
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_conta_receber_parcela_protegida before update or delete on conta_receber_parcela
    for each row execute function conta_receber_parcela_protegida();

create function conta_receber_imutavel() returns trigger as $$
begin
    raise exception 'O título de conta a receber é imutável';
end;
$$ language plpgsql;
create trigger tg_conta_receber_imutavel before update or delete on conta_receber
    for each row execute function conta_receber_imutavel();

-- Divergência: só a resolução de uma divergência aberta pode mudar; o fato registrado nunca.
create function conta_receber_divergencia_protegida() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'A divergência de conta a receber não pode ser apagada';
    end if;
    if old.situacao <> 'ABERTA' then
        raise exception 'A divergência já resolvida é imutável';
    end if;
    if (new.id, new.loja_id, new.conta_id, new.parcela_id, new.chave_operacao, new.impressao, new.valor_esperado,
        new.valor_recebido, new.diferenca, new.motivo, new.conciliacao_transacao_id, new.registrada_por, new.criado_em)
       is distinct from
       (old.id, old.loja_id, old.conta_id, old.parcela_id, old.chave_operacao, old.impressao, old.valor_esperado,
        old.valor_recebido, old.diferenca, old.motivo, old.conciliacao_transacao_id, old.registrada_por, old.criado_em) then
        raise exception 'Os dados da divergência registrada não podem ser alterados';
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_conta_receber_divergencia_protegida before update or delete on conta_receber_divergencia
    for each row execute function conta_receber_divergencia_protegida();
