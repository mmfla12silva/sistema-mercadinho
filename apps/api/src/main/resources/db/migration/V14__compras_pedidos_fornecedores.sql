-- COM-01: fornecedores completos, pedidos de compra com aprovação e recebimento parcial conciliado ao pedido.
-- Tudo por loja. Recebimentos continuam imutáveis; o cancelamento do saldo pendente só marca o pedido.

-- Permissões novas. COMPRA_GERENCIAR: fornecedores e pedidos (rascunho, edição, cancelamento).
-- COMPRA_APROVAR: aprovar o pedido para entrega. Perfis padrão já existentes recebem aqui; lojas novas, por PerfisPadrao.
insert into perfil_permissao (perfil_id, permissao)
select id, 'COMPRA_GERENCIAR' from perfil
where padrao and nome in ('Administrador', 'Gerente', 'Estoquista')
on conflict do nothing;
insert into perfil_permissao (perfil_id, permissao)
select id, 'COMPRA_APROVAR' from perfil
where padrao and nome in ('Administrador', 'Gerente')
on conflict do nothing;

-- Cadastro completo do fornecedor.
alter table fornecedor
    add column contato      varchar(120),
    add column telefone     varchar(30),
    add column email        varchar(120),
    add column observacao   varchar(200),
    add column atualizado_em timestamptz not null default now();

-- Contador por loja do número do pedido (sequência legível, sem lacunas por concorrência).
create table pedido_compra_contador (
    loja_id uuid primary key references loja (id),
    ultimo  integer not null
);

create table pedido_compra (
    id                 uuid primary key,
    loja_id            uuid         not null references loja (id),
    numero             integer      not null,
    fornecedor_id      uuid         not null,
    -- RASCUNHO -> APROVADO -> PARCIAL -> RECEBIDO; o saldo pendente pode ser cancelado (SALDO_CANCELADO);
    -- pedido sem nenhuma entrega pode ser cancelado por inteiro (CANCELADO).
    status             varchar(20)  not null
                       check (status in ('RASCUNHO', 'APROVADO', 'PARCIAL', 'RECEBIDO', 'SALDO_CANCELADO', 'CANCELADO')),
    previsao_entrega   date,
    observacao         varchar(200),
    criado_por         uuid         not null references usuario (id),
    criado_em          timestamptz  not null default now(),
    atualizado_em      timestamptz  not null default now(),
    aprovado_por       uuid references usuario (id),
    aprovado_em        timestamptz,
    cancelado_por      uuid references usuario (id),
    cancelado_em       timestamptz,
    cancelamento_motivo varchar(200),
    unique (id, loja_id),
    unique (loja_id, numero),
    foreign key (fornecedor_id, loja_id) references fornecedor (id, loja_id)
);
create index ix_pedido_compra_loja on pedido_compra (loja_id, criado_em desc);

create table pedido_compra_item (
    id                  uuid primary key,
    loja_id             uuid          not null references loja (id),
    pedido_id           uuid          not null,
    produto_id          uuid          not null,
    -- unidade do produto no momento do pedido (a conversão de embalagem fica em CAT-02)
    unidade             varchar(10)   not null,
    quantidade          numeric(14,3) not null check (quantidade > 0),
    custo_unitario      numeric(14,4) not null check (custo_unitario >= 0),
    -- acumulados atualizados na mesma transação do recebimento / cancelamento do saldo
    quantidade_recebida numeric(14,3) not null default 0 check (quantidade_recebida >= 0),
    quantidade_cancelada numeric(14,3) not null default 0 check (quantidade_cancelada >= 0),
    unique (id, loja_id),
    unique (pedido_id, produto_id),
    foreign key (pedido_id, loja_id) references pedido_compra (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_pedido_compra_item_pedido on pedido_compra_item (pedido_id);

-- Vínculo do recebimento com o pedido. Colunas nulas: recebimento avulso segue como antes.
alter table recebimento
    add column pedido_compra_id uuid,
    add foreign key (pedido_compra_id, loja_id) references pedido_compra (id, loja_id);
create index ix_recebimento_pedido on recebimento (pedido_compra_id);

alter table recebimento_item
    add column pedido_item_id uuid,
    -- QUANTIDADE (acima do saldo pendente), CUSTO (diferente do pedido) ou ambos separados por vírgula
    add column divergencia   varchar(30),
    add column justificativa varchar(200),
    add foreign key (pedido_item_id, loja_id) references pedido_compra_item (id, loja_id),
    add check (divergencia is null or justificativa is not null);
create index ix_recebimento_item_pedido on recebimento_item (pedido_item_id);
