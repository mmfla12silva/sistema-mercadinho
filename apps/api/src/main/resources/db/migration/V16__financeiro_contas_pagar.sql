-- FIN-01: contas a pagar (obrigações) ligadas a compras e despesas, com parcelas, baixas parciais e estornos.
-- Tudo por loja. Baixas são imutáveis: o estorno é um novo lançamento que referencia a baixa original.

-- Permissões novas. FINANCEIRO_GERENCIAR: gerar obrigações e registrar baixas. FINANCEIRO_CONSULTAR: consultar
-- obrigações e o fluxo. O estorno de baixa reaproveita ESTORNO_APROVAR. Perfis padrão existentes recebem aqui;
-- lojas novas, por PerfisPadrao.
insert into perfil_permissao (perfil_id, permissao)
select id, 'FINANCEIRO_GERENCIAR' from perfil
where padrao and nome in ('Administrador', 'Gerente')
on conflict do nothing;
insert into perfil_permissao (perfil_id, permissao)
select id, 'FINANCEIRO_CONSULTAR' from perfil
where padrao and nome in ('Administrador', 'Gerente')
on conflict do nothing;

create table conta_pagar_contador (
    loja_id uuid primary key references loja (id),
    ultimo  integer not null
);

create table conta_pagar (
    id               uuid primary key,
    loja_id          uuid         not null references loja (id),
    numero           integer      not null,
    origem           varchar(10)  not null check (origem in ('COMPRA', 'DESPESA')),
    pedido_compra_id uuid,
    fornecedor_id    uuid,
    descricao        varchar(120) not null check (length(trim(descricao)) >= 3),
    categoria        varchar(40),
    documento_ref    varchar(60),
    chave_operacao   varchar(80)  not null,
    impressao        varchar(64)  not null,
    valor_total      numeric(14,2) not null check (valor_total > 0),
    criado_por       uuid         not null references usuario (id),
    criado_em        timestamptz  not null default now(),
    unique (id, loja_id),
    unique (loja_id, numero),
    unique (loja_id, chave_operacao),
    foreign key (pedido_compra_id, loja_id) references pedido_compra (id, loja_id),
    foreign key (fornecedor_id, loja_id) references fornecedor (id, loja_id),
    check ((origem = 'COMPRA') = (pedido_compra_id is not null))
);
-- Compra a prazo gera a obrigação uma única vez, mesmo sob requisições simultâneas.
create unique index ux_conta_pagar_pedido on conta_pagar (loja_id, pedido_compra_id) where pedido_compra_id is not null;
create index ix_conta_pagar_loja on conta_pagar (loja_id, numero desc);

create table conta_pagar_parcela (
    id          uuid primary key,
    loja_id     uuid          not null references loja (id),
    conta_id    uuid          not null,
    numero      integer       not null check (numero >= 1),
    vencimento  date          not null,
    valor       numeric(14,2) not null check (valor > 0),
    -- saldo pago líquido (pagamentos - estornos); mantido na mesma transação das baixas, sob bloqueio da conta
    valor_pago  numeric(14,2) not null default 0,
    unique (id, loja_id),
    unique (conta_id, numero),
    foreign key (conta_id, loja_id) references conta_pagar (id, loja_id),
    check (valor_pago >= 0 and valor_pago <= valor)
);
create index ix_conta_pagar_parcela_venc on conta_pagar_parcela (loja_id, vencimento);

create table conta_pagar_baixa (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    conta_id       uuid          not null,
    parcela_id     uuid          not null,
    tipo           varchar(10)   not null check (tipo in ('PAGAMENTO', 'ESTORNO')),
    valor          numeric(14,2) not null check (valor > 0),
    -- data em que o dinheiro saiu (pagamento) ou em que o estorno foi lançado: define o fluxo realizado
    data_efetiva   date          not null,
    meio           varchar(30),
    observacao     varchar(200),
    chave_operacao varchar(80)   not null,
    impressao      varchar(64)   not null,
    baixa_origem_id uuid,
    operador_id    uuid          not null references usuario (id),
    criado_em      timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    foreign key (parcela_id, loja_id) references conta_pagar_parcela (id, loja_id),
    foreign key (baixa_origem_id, loja_id) references conta_pagar_baixa (id, loja_id),
    check ((tipo = 'ESTORNO') = (baixa_origem_id is not null)),
    check (tipo = 'ESTORNO' or meio is not null),
    check (tipo = 'PAGAMENTO' or length(trim(coalesce(observacao, ''))) >= 3)
);
-- Cada baixa é estornada no máximo uma vez, inclusive sob estornos simultâneos.
create unique index ux_conta_pagar_estorno on conta_pagar_baixa (baixa_origem_id) where baixa_origem_id is not null;
create index ix_conta_pagar_baixa_data on conta_pagar_baixa (loja_id, data_efetiva);
create index ix_conta_pagar_baixa_conta on conta_pagar_baixa (conta_id);

create function conta_pagar_baixa_imutavel() returns trigger as $$
begin
    raise exception 'A baixa de conta a pagar é imutável: registre um estorno';
end;
$$ language plpgsql;
create trigger tg_conta_pagar_baixa_imutavel before update or delete on conta_pagar_baixa
    for each row execute function conta_pagar_baixa_imutavel();

-- Parcela e conta: nada é apagado e só o valor pago da parcela muda.
create function conta_pagar_parcela_protegida() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'A parcela de conta a pagar não pode ser apagada';
    end if;
    if (new.id, new.loja_id, new.conta_id, new.numero, new.vencimento, new.valor)
       is distinct from (old.id, old.loja_id, old.conta_id, old.numero, old.vencimento, old.valor) then
        raise exception 'Vencimento e valor da parcela não podem ser alterados';
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_conta_pagar_parcela_protegida before update or delete on conta_pagar_parcela
    for each row execute function conta_pagar_parcela_protegida();

create function conta_pagar_imutavel() returns trigger as $$
begin
    raise exception 'A obrigação de conta a pagar é imutável';
end;
$$ language plpgsql;
create trigger tg_conta_pagar_imutavel before update or delete on conta_pagar
    for each row execute function conta_pagar_imutavel();
