-- CAT-01: produtos, códigos (SKU e múltiplos códigos de barras) e histórico de preços, sempre por loja.

create table produto (
    id            uuid primary key,
    loja_id       uuid          not null references loja (id),
    sku           varchar(40)   not null,
    descricao     varchar(160)  not null,
    unidade       varchar(10)   not null check (unidade in ('UN', 'KG', 'G', 'L', 'ML', 'CX', 'PCT')),
    preco_atual   numeric(14,2) not null check (preco_atual > 0),
    ativo         boolean       not null default true,
    criado_em     timestamptz   not null default now(),
    atualizado_em timestamptz   not null default now(),
    unique (id, loja_id)
);
-- SKU único por loja, sem diferenciar maiúsculas.
create unique index ux_produto_loja_sku on produto (loja_id, lower(sku));
create index ix_produto_loja_descricao on produto (loja_id, lower(descricao));

-- Um produto pode ter vários códigos; cada código identifica um único produto da loja.
-- A chave composta impede vincular o código a produto de outra loja.
create table produto_codigo (
    id         uuid primary key,
    loja_id    uuid         not null references loja (id),
    produto_id uuid         not null,
    codigo     varchar(64)  not null,
    criado_em  timestamptz  not null default now(),
    foreign key (produto_id, loja_id) references produto (id, loja_id),
    unique (loja_id, codigo)
);
create index ix_produto_codigo_produto on produto_codigo (produto_id);

-- Histórico de preços: cada alteração fecha a vigência anterior e abre uma nova. Nada é apagado,
-- para que preços aplicados em vendas concluídas continuem consultáveis.
create table produto_preco (
    id          uuid primary key,
    loja_id     uuid          not null references loja (id),
    produto_id  uuid          not null,
    preco       numeric(14,2) not null check (preco > 0),
    vigente_de  timestamptz   not null default now(),
    vigente_ate timestamptz,
    operador_id uuid          references usuario (id),
    motivo      varchar(200),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
-- No máximo um preço vigente por produto.
create unique index ux_produto_preco_vigente on produto_preco (produto_id) where vigente_ate is null;
create index ix_produto_preco_produto on produto_preco (produto_id, vigente_de desc);

create function produto_preco_imutavel() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O histórico de preços não pode ser apagado';
    end if;
    if new.id <> old.id or new.loja_id <> old.loja_id or new.produto_id <> old.produto_id
       or new.preco <> old.preco or new.vigente_de <> old.vigente_de
       or new.operador_id is distinct from old.operador_id or new.motivo is distinct from old.motivo
       or old.vigente_ate is not null then
        raise exception 'O histórico de preços só permite encerrar a vigência';
    end if;
    return new;
end;
$$ language plpgsql;

create trigger tg_produto_preco_imutavel
    before update or delete on produto_preco
    for each row execute function produto_preco_imutavel();
