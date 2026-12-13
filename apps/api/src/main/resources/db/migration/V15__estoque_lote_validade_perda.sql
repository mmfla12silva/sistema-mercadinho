-- EST-03: lote e validade, saída pelo primeiro vencimento, perdas (descarte) e reposição. Tudo por loja.
-- Só cria estruturas novas: o saldo, os movimentos e os recebimentos existentes não são alterados. Itens recebidos
-- antes desta versão não ganham saldo por lote (a quantidade restante de cada um não é conhecida); eles continuam
-- no saldo do produto, como estoque sem lote.

-- Política por produto: estoque mínimo (reposição) e se o produto exige validade no recebimento.
create table produto_estoque_politica (
    produto_id        uuid          primary key,
    loja_id           uuid          not null references loja (id),
    estoque_minimo    numeric(14,3) not null default 0 check (estoque_minimo >= 0),
    controla_validade boolean       not null default false,
    atualizado_em     timestamptz   not null default now(),
    atualizado_por    uuid          not null references usuario (id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_produto_estoque_politica_loja on produto_estoque_politica (loja_id);

-- Política da loja para validade. Sem linha valem os padrões: bloquear item vencido e alertar 7 dias antes.
-- A decisão da loja sobre o bloqueio segue pendente (ver #24 e a especificação); por isso é parametrizável.
create table loja_politica_validade (
    loja_id        uuid        primary key references loja (id),
    bloquear_vencido boolean   not null,
    dias_alerta    smallint    not null check (dias_alerta between 0 and 365),
    atualizada_em  timestamptz not null default now(),
    atualizada_por uuid        not null references usuario (id)
);

-- Saldo por lote. Cada item de recebimento com lote ou validade gera um lote; a quantidade é atualizada na mesma
-- transação dos movimentos (sempre sob a trava do saldo do produto) e nunca fica negativa.
create table estoque_lote (
    id                 uuid          primary key,
    loja_id            uuid          not null references loja (id),
    produto_id         uuid          not null,
    lote               varchar(40),
    validade           date,
    quantidade_inicial numeric(14,3) not null check (quantidade_inicial > 0),
    quantidade         numeric(14,3) not null check (quantidade >= 0),
    recebimento_item_id uuid         not null,
    criado_em          timestamptz   not null default now(),
    unique (id, loja_id),
    unique (recebimento_item_id),
    check (lote is not null or validade is not null),
    foreign key (produto_id, loja_id) references produto (id, loja_id),
    foreign key (recebimento_item_id, loja_id) references recebimento_item (id, loja_id)
);
create index ix_estoque_lote_produto on estoque_lote (produto_id, validade nulls last, criado_em) where quantidade > 0;
create index ix_estoque_lote_validade on estoque_lote (loja_id, validade) where quantidade > 0;

-- Razão por lote: quanto de cada movimento entrou ou saiu de cada lote (entradas positivas, saídas negativas).
-- A quantidade do lote é sempre a soma destas linhas. Nunca é alterado nem apagado.
create table estoque_movimento_lote (
    id           uuid          primary key,
    loja_id      uuid          not null references loja (id),
    movimento_id uuid          not null references estoque_movimento (id),
    lote_id      uuid          not null,
    quantidade   numeric(14,3) not null check (quantidade <> 0),
    unique (movimento_id, lote_id),
    foreign key (lote_id, loja_id) references estoque_lote (id, loja_id)
);
create index ix_estoque_movimento_lote_lote on estoque_movimento_lote (lote_id);

-- Perda (descarte) registrada direto no estoque. A chave de operação, gerada pelo cliente, garante uma única baixa
-- mesmo com reenvio; a impressão digital detecta reuso da chave com outro conteúdo.
create table estoque_perda (
    id             uuid          primary key,
    loja_id        uuid          not null references loja (id),
    chave_operacao varchar(80)   not null,
    impressao      varchar(64)   not null,
    produto_id     uuid          not null,
    lote_id        uuid,
    quantidade     numeric(14,3) not null check (quantidade > 0),
    motivo         varchar(12)   not null check (motivo in ('VENCIMENTO', 'AVARIA', 'QUEBRA', 'EXTRAVIO', 'OUTRO')),
    observacao     varchar(200),
    movimento_id   uuid          not null,
    operador_id    uuid          not null references usuario (id),
    criado_em      timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    unique (movimento_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id),
    foreign key (lote_id, loja_id) references estoque_lote (id, loja_id),
    -- adiada até o fim da transação: a perda reserva a chave antes de lançar o movimento
    foreign key (movimento_id) references estoque_movimento (id) deferrable initially deferred,
    check (motivo not in ('EXTRAVIO', 'OUTRO') or (observacao is not null and length(trim(observacao)) >= 3))
);
create index ix_estoque_perda_produto on estoque_perda (loja_id, produto_id, criado_em desc);

create trigger tg_estoque_movimento_lote_imutavel before update or delete on estoque_movimento_lote
    for each row execute function registro_imutavel();
create trigger tg_estoque_perda_imutavel before update or delete on estoque_perda
    for each row execute function registro_imutavel();
