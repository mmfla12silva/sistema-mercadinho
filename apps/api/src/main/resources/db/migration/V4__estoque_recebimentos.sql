-- EST-01: fornecedores, recebimentos de mercadoria, movimentos e saldo de estoque, sempre por loja.

-- Cadastro mínimo de fornecedor para identificar a origem do recebimento (COM-01 amplia o cadastro).
create table fornecedor (
    id        uuid primary key,
    loja_id   uuid         not null references loja (id),
    nome      varchar(120) not null,
    documento varchar(20),
    ativo     boolean      not null default true,
    criado_em timestamptz  not null default now(),
    unique (id, loja_id)
);
create unique index ux_fornecedor_loja_nome on fornecedor (loja_id, lower(nome));

-- Recebimento confirmado. A chave de operação, gerada pelo cliente, garante uma única entrada por
-- loja mesmo se a requisição for reenviada; a impressão digital detecta reuso da chave com outro conteúdo.
create table recebimento (
    id               uuid primary key,
    loja_id          uuid         not null references loja (id),
    chave_operacao   varchar(80)  not null,
    impressao        varchar(64)  not null,
    fornecedor_id    uuid,
    documento_ref    varchar(60),
    observacao       varchar(200),
    operador_id      uuid         not null references usuario (id),
    confirmado_em    timestamptz  not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    foreign key (fornecedor_id, loja_id) references fornecedor (id, loja_id)
);

create table recebimento_item (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    recebimento_id uuid          not null,
    produto_id     uuid          not null,
    quantidade     numeric(14,3) not null check (quantidade > 0),
    custo_unitario numeric(14,4) not null check (custo_unitario >= 0),
    lote           varchar(40),
    validade       date,
    unique (id, loja_id),
    foreign key (recebimento_id, loja_id) references recebimento (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_recebimento_item_recebimento on recebimento_item (recebimento_id);

-- Razão de movimentos: cada lançamento tem tipo, origem e responsável. Quantidade com sinal
-- (entradas positivas, saídas negativas). Nunca é alterado nem apagado.
create table estoque_movimento (
    id          uuid primary key,
    loja_id     uuid          not null references loja (id),
    produto_id  uuid          not null,
    tipo        varchar(30)   not null
                check (tipo in ('ENTRADA_RECEBIMENTO', 'VENDA', 'DEVOLUCAO_CLIENTE', 'PERDA', 'AJUSTE')),
    quantidade  numeric(14,3) not null check (quantidade <> 0),
    origem_tipo varchar(30)   not null,
    origem_id   uuid          not null,
    operador_id uuid          not null references usuario (id),
    criado_em   timestamptz   not null default now(),
    foreign key (produto_id, loja_id) references produto (id, loja_id),
    -- um lançamento por origem: o mesmo item de recebimento nunca gera duas entradas
    unique (loja_id, tipo, origem_tipo, origem_id)
);
create index ix_estoque_movimento_produto on estoque_movimento (produto_id, criado_em desc);

-- Saldo consultável por produto, atualizado na mesma transação que grava os movimentos.
create table estoque_saldo (
    produto_id    uuid          primary key,
    loja_id       uuid          not null references loja (id),
    quantidade    numeric(14,3) not null,
    atualizado_em timestamptz   not null default now(),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_estoque_saldo_loja on estoque_saldo (loja_id);

create function registro_imutavel() returns trigger as $$
begin
    raise exception 'O registro % é imutável e não pode ser alterado nem apagado', tg_table_name;
end;
$$ language plpgsql;

create trigger tg_recebimento_imutavel before update or delete on recebimento
    for each row execute function registro_imutavel();
create trigger tg_recebimento_item_imutavel before update or delete on recebimento_item
    for each row execute function registro_imutavel();
create trigger tg_estoque_movimento_imutavel before update or delete on estoque_movimento
    for each row execute function registro_imutavel();
