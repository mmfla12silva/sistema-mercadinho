-- EST-02: contagem, perdas e ajustes com motivo e aprovação. A aprovação gera um único movimento
-- rastreável (estoque_movimento, origem AJUSTE_ESTOQUE) e atualiza o saldo na mesma transação.

create table ajuste_estoque (
    id                 uuid primary key,
    loja_id            uuid          not null references loja (id),
    chave_operacao     varchar(80)   not null,
    impressao          varchar(64)   not null,
    tipo               varchar(10)   not null check (tipo in ('CONTAGEM', 'PERDA', 'AJUSTE')),
    status             varchar(15)   not null default 'PENDENTE'
                       check (status in ('PENDENTE', 'APROVADO', 'REJEITADO', 'SEM_DIVERGENCIA')),
    produto_id         uuid          not null,
    -- saldo do sistema no instante do registro (referência da divergência)
    saldo_sistema      numeric(14,3) not null,
    -- só na contagem: quantidade física encontrada
    quantidade_contada numeric(14,3) check (quantidade_contada is null or quantidade_contada >= 0),
    -- variação com sinal aplicada ao saldo na aprovação (contagem: contada - saldo_sistema)
    variacao           numeric(14,3) not null,
    motivo             varchar(200)  not null check (length(trim(motivo)) >= 3),
    solicitante_id     uuid          not null references usuario (id),
    criado_em          timestamptz   not null default now(),
    decisor_id         uuid references usuario (id),
    decidido_em        timestamptz,
    decisao_motivo     varchar(200),
    movimento_id       uuid,
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    foreign key (produto_id, loja_id) references produto (id, loja_id),
    check (tipo = 'CONTAGEM' or quantidade_contada is null),
    check (tipo <> 'CONTAGEM' or quantidade_contada is not null),
    check (tipo <> 'PERDA' or variacao < 0),
    check ((status = 'SEM_DIVERGENCIA') = (variacao = 0)),
    -- decisão completa e coerente: aprovado tem movimento; pendente e sem divergência não têm decisão
    check ((status in ('APROVADO', 'REJEITADO')) = (decisor_id is not null and decidido_em is not null)),
    check ((status = 'APROVADO') = (movimento_id is not null))
);
create index ix_ajuste_estoque_loja_status on ajuste_estoque (loja_id, status, criado_em desc);
create index ix_ajuste_estoque_produto on ajuste_estoque (produto_id, criado_em desc);

-- Só a decisão de um ajuste pendente pode alterar a linha; depois dela, e nos dados do pedido, nada muda.
create function ajuste_estoque_protegido() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O registro % é imutável e não pode ser alterado nem apagado', tg_table_name;
    end if;
    if old.status <> 'PENDENTE' then
        raise exception 'O registro % já decidido é imutável e não pode ser alterado nem apagado', tg_table_name;
    end if;
    if (new.id, new.loja_id, new.chave_operacao, new.impressao, new.tipo, new.produto_id, new.saldo_sistema,
        new.quantidade_contada, new.variacao, new.motivo, new.solicitante_id, new.criado_em)
       is distinct from
       (old.id, old.loja_id, old.chave_operacao, old.impressao, old.tipo, old.produto_id, old.saldo_sistema,
        old.quantidade_contada, old.variacao, old.motivo, old.solicitante_id, old.criado_em) then
        raise exception 'Os dados do pedido de % não podem ser alterados', tg_table_name;
    end if;
    return new;
end;
$$ language plpgsql;

create trigger tg_ajuste_estoque_protegido before update or delete on ajuste_estoque
    for each row execute function ajuste_estoque_protegido();
