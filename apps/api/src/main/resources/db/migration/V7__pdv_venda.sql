-- PDV-02: venda concluída com itens, pagamentos, troco, baixa de estoque e lançamento no caixa, sempre por loja.
-- Tudo é gravado na mesma transação (ver VendaService). Vendas, itens e pagamentos são imutáveis: alterações
-- posteriores ocorrem por eventos de cancelamento ou devolução, que referenciam a venda original.

-- Numeração sequencial por loja do comprovante. O contador é atualizado na mesma transação da venda.
create table venda_contador (
    loja_id uuid   primary key references loja (id),
    ultimo  bigint not null
);

create table venda (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    numero         bigint        not null,
    -- A chave de operação, gerada pelo cliente uma vez por venda, garante uma única venda mesmo com reenvio;
    -- a impressão digital detecta reuso da chave com outro conteúdo.
    chave_operacao varchar(80)   not null,
    impressao      varchar(64)   not null,
    turno_id       uuid          not null,
    operador_id    uuid          not null references usuario (id),
    status         varchar(10)   not null default 'CONCLUIDA' check (status in ('CONCLUIDA')),
    subtotal       numeric(14,2) not null check (subtotal > 0),
    desconto_total numeric(14,2) not null default 0 check (desconto_total >= 0 and desconto_total <= subtotal),
    total          numeric(14,2) not null check (total > 0),
    total_pago     numeric(14,2) not null,
    troco          numeric(14,2) not null default 0 check (troco >= 0),
    caixa_movimento_id uuid,
    -- quem aprovou o desconto (obrigatório quando há desconto): o próprio operador, se puder, ou o gerente presente
    desconto_aprovador_id uuid references usuario (id),
    criado_em      timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    unique (loja_id, numero),
    foreign key (turno_id, loja_id) references turno_caixa (id, loja_id),
    -- adiada até o fim da transação: a venda reserva a chave antes do lançamento no caixa
    foreign key (caixa_movimento_id, loja_id) references caixa_movimento (id, loja_id) deferrable initially deferred,
    check (total = subtotal - desconto_total),
    check (total_pago = total + troco),
    check (desconto_total = 0 or desconto_aprovador_id is not null)
);
create index ix_venda_turno on venda (turno_id, criado_em);
create index ix_venda_loja_criado on venda (loja_id, criado_em desc);

-- O preço, a descrição e a unidade ficam copiados na linha: continuam valendo depois de alterações no catálogo.
create table venda_item (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    venda_id       uuid          not null,
    produto_id     uuid          not null,
    sku            varchar(40)   not null,
    descricao      varchar(160)  not null,
    unidade        varchar(10)   not null,
    quantidade     numeric(14,3) not null check (quantidade > 0),
    preco_unitario numeric(14,2) not null check (preco_unitario > 0),
    desconto       numeric(14,2) not null default 0 check (desconto >= 0),
    total          numeric(14,2) not null check (total >= 0),
    unique (id, loja_id),
    foreign key (venda_id, loja_id) references venda (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id),
    check (desconto <= round(quantidade * preco_unitario, 2))
);
create index ix_venda_item_venda on venda_item (venda_id);
create index ix_venda_item_produto on venda_item (produto_id);

-- Pagamento da venda. Em dinheiro, `valor` é o que o cliente entregou (o troco fica na venda); em cartão ou Pix,
-- `valor` é o confirmado externamente e `referencia_externa` identifica a transação (NSU, autorização, txid).
-- A referência é única por loja e meio: repetir a mesma transação nunca cobra nem baixa estoque de novo.
create table venda_pagamento (
    id                 uuid primary key,
    loja_id            uuid          not null references loja (id),
    venda_id           uuid          not null,
    meio               varchar(15)   not null check (meio in ('DINHEIRO', 'CARTAO_DEBITO', 'CARTAO_CREDITO', 'PIX')),
    valor              numeric(14,2) not null check (valor > 0),
    referencia_externa varchar(80),
    foreign key (venda_id, loja_id) references venda (id, loja_id),
    check ((meio = 'DINHEIRO') = (referencia_externa is null))
);
create index ix_venda_pagamento_venda on venda_pagamento (venda_id);
create unique index ux_venda_pagamento_referencia on venda_pagamento (loja_id, meio, lower(referencia_externa))
    where referencia_externa is not null;

-- O dinheiro líquido da venda (entregue menos troco) entra no numerário do turno como movimento VENDA.
alter table caixa_movimento drop constraint caixa_movimento_tipo_check;
alter table caixa_movimento add constraint caixa_movimento_tipo_check
    check (tipo in ('FUNDO_INICIAL', 'SUPRIMENTO', 'SANGRIA', 'VENDA'));

create trigger tg_venda_imutavel before update or delete on venda
    for each row execute function registro_imutavel();
create trigger tg_venda_item_imutavel before update or delete on venda_item
    for each row execute function registro_imutavel();
create trigger tg_venda_pagamento_imutavel before update or delete on venda_pagamento
    for each row execute function registro_imutavel();
