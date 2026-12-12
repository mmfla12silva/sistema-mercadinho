-- MIG-01: carga inicial de produtos e saldos a partir de planilha, com simulação prévia.
-- Cada carga confirmada é única por loja (chave e conteúdo), registra todas as linhas (inclusive erros) e
-- lança o saldo como diferença entre o inventário da planilha e o saldo atual, nunca como soma cega.

alter table estoque_movimento drop constraint estoque_movimento_tipo_check;
alter table estoque_movimento add constraint estoque_movimento_tipo_check
    check (tipo in ('ENTRADA_RECEBIMENTO', 'VENDA', 'DEVOLUCAO_CLIENTE', 'PERDA', 'AJUSTE', 'CARGA_INICIAL'));

create table carga_inicial (
    id                  uuid primary key,
    loja_id             uuid         not null references loja (id),
    chave_carga         varchar(80)  not null,
    impressao           varchar(64)  not null,
    arquivo_nome        varchar(120),
    operador_id         uuid         not null references usuario (id),
    total_linhas        integer      not null,
    produtos_criados    integer      not null,
    produtos_existentes integer      not null,
    linhas_com_erro     integer      not null,
    ajustes_saldo       integer      not null,
    criado_em           timestamptz  not null default now(),
    unique (id, loja_id),
    -- a mesma chave, ou o mesmo conteúdo, nunca gera uma segunda carga na loja
    unique (loja_id, chave_carga),
    unique (loja_id, impressao)
);

create table carga_inicial_item (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    carga_id       uuid          not null,
    linha          integer       not null,
    sku            varchar(80),
    descricao      varchar(200),
    situacao       varchar(12)   not null check (situacao in ('CRIADO', 'EXISTENTE', 'ERRO')),
    produto_id     uuid,
    saldo_anterior numeric(14,3),
    saldo_planilha numeric(14,3),
    ajuste         numeric(14,3),
    erro_codigo    varchar(40),
    mensagem       varchar(500),
    unique (id, loja_id),
    unique (carga_id, linha),
    foreign key (carga_id, loja_id) references carga_inicial (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_carga_inicial_item_carga on carga_inicial_item (carga_id, linha);

create trigger tg_carga_inicial_imutavel before update or delete on carga_inicial
    for each row execute function registro_imutavel();
create trigger tg_carga_inicial_item_imutavel before update or delete on carga_inicial_item
    for each row execute function registro_imutavel();
