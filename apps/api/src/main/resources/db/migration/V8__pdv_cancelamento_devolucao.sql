-- PDV-03: cancelamento e devolução de vendas. A venda original continua imutável (V7); cada cancelamento ou
-- devolução é um evento que referencia a venda, o item original, o motivo, o responsável, o destino físico do item,
-- o estoque, a restituição por meio de pagamento e, em dinheiro, o lançamento no numerário do turno.

-- Devolução em dinheiro sai do numerário do turno em que é paga (saída, como a sangria).
alter table caixa_movimento drop constraint caixa_movimento_tipo_check;
alter table caixa_movimento add constraint caixa_movimento_tipo_check
    check (tipo in ('FUNDO_INICIAL', 'SUPRIMENTO', 'SANGRIA', 'VENDA', 'DEVOLUCAO'));

create table venda_devolucao (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    venda_id       uuid          not null,
    -- sequência por venda (1, 2, ...), atribuída com a venda travada
    numero         integer       not null check (numero > 0),
    tipo           varchar(12)   not null check (tipo in ('CANCELAMENTO', 'DEVOLUCAO')),
    chave_operacao varchar(80)   not null,
    impressao      varchar(64)   not null,
    -- turno em que a restituição em dinheiro sai do caixa; operador_id é quem aprovou (ESTORNO_APROVAR)
    turno_id       uuid          not null,
    operador_id    uuid          not null references usuario (id),
    motivo         varchar(200)  not null check (length(trim(motivo)) >= 3),
    valor_total    numeric(14,2) not null check (valor_total >= 0),
    caixa_movimento_id uuid,
    criado_em      timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    unique (venda_id, numero),
    foreign key (venda_id, loja_id) references venda (id, loja_id),
    foreign key (turno_id, loja_id) references turno_caixa (id, loja_id),
    foreign key (caixa_movimento_id, loja_id) references caixa_movimento (id, loja_id) deferrable initially deferred
);
create index ix_venda_devolucao_venda on venda_devolucao (venda_id);
create index ix_venda_devolucao_turno on venda_devolucao (turno_id, criado_em);

-- `destino` é o destino físico do item: REVENDA volta ao saldo (movimento DEVOLUCAO_CLIENTE); DESCARTE (avaria,
-- validade) não volta ao saldo vendável e fica registrado aqui.
create table venda_devolucao_item (
    id            uuid primary key,
    loja_id       uuid          not null references loja (id),
    devolucao_id  uuid          not null,
    venda_item_id uuid          not null,
    produto_id    uuid          not null,
    quantidade    numeric(14,3) not null check (quantidade > 0),
    valor         numeric(14,2) not null check (valor >= 0),
    destino       varchar(10)   not null check (destino in ('REVENDA', 'DESCARTE')),
    unique (id, loja_id),
    unique (devolucao_id, venda_item_id),
    foreign key (devolucao_id, loja_id) references venda_devolucao (id, loja_id),
    foreign key (venda_item_id, loja_id) references venda_item (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_venda_devolucao_item_origem on venda_devolucao_item (venda_item_id);

-- Restituição por meio. Em cartão ou Pix, `referencia_externa` identifica o estorno já confirmado externamente
-- (única por loja e meio: repetir a mesma transação nunca restitui duas vezes).
create table venda_devolucao_restituicao (
    id                 uuid primary key,
    loja_id            uuid          not null references loja (id),
    devolucao_id       uuid          not null,
    meio               varchar(15)   not null check (meio in ('DINHEIRO', 'CARTAO_DEBITO', 'CARTAO_CREDITO', 'PIX')),
    valor              numeric(14,2) not null check (valor > 0),
    referencia_externa varchar(80),
    foreign key (devolucao_id, loja_id) references venda_devolucao (id, loja_id),
    check ((meio = 'DINHEIRO') = (referencia_externa is null))
);
create index ix_venda_devolucao_restituicao on venda_devolucao_restituicao (devolucao_id);
create unique index ux_venda_devolucao_restituicao_ref
    on venda_devolucao_restituicao (loja_id, meio, lower(referencia_externa)) where referencia_externa is not null;

create trigger tg_venda_devolucao_imutavel before update or delete on venda_devolucao
    for each row execute function registro_imutavel();
create trigger tg_venda_devolucao_item_imutavel before update or delete on venda_devolucao_item
    for each row execute function registro_imutavel();
create trigger tg_venda_devolucao_restituicao_imutavel before update or delete on venda_devolucao_restituicao
    for each row execute function registro_imutavel();
