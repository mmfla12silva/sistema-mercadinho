-- CX-02: fechamento do turno com conciliação do numerário.
-- O esperado é o saldo dos movimentos CONFIRMADOS (fundo + vendas em dinheiro + suprimentos - sangrias - devoluções).
-- O contado é informado pelo operador; a diferença (contado - esperado) e a justificativa ficam gravadas.
-- Nota de versão: V8 é reservada para PDV-03 (#12). Mantenha a ordem de merge (#12 antes) para não gerar
-- migração fora de ordem em bancos já migrados.

create table fechamento_turno (
    id                  uuid primary key,
    loja_id             uuid          not null references loja (id),
    turno_id            uuid          not null,
    chave_operacao      varchar(80)   not null,
    impressao           varchar(64)   not null,
    operador_id         uuid          not null references usuario (id),
    -- composição do numerário esperado (somente movimentos confirmados)
    fundo_inicial       numeric(14,2) not null check (fundo_inicial >= 0),
    total_vendas        numeric(14,2) not null check (total_vendas >= 0),
    total_suprimentos   numeric(14,2) not null check (total_suprimentos >= 0),
    total_sangrias      numeric(14,2) not null check (total_sangrias >= 0),
    total_devolucoes    numeric(14,2) not null check (total_devolucoes >= 0),
    esperado            numeric(14,2) not null check (esperado >= 0),
    contado             numeric(14,2) not null check (contado >= 0),
    diferenca           numeric(14,2) not null,
    justificativa       varchar(200),
    -- meios sem numerário físico, só para conferência com a maquininha e o extrato Pix
    total_cartao_debito  numeric(14,2) not null default 0,
    total_cartao_credito numeric(14,2) not null default 0,
    total_pix            numeric(14,2) not null default 0,
    fechado_em          timestamptz   not null default now(),
    unique (id, loja_id),
    unique (turno_id),
    unique (loja_id, chave_operacao),
    foreign key (turno_id, loja_id) references turno_caixa (id, loja_id),
    check (diferenca = contado - esperado),
    check (diferenca = 0 or length(trim(coalesce(justificativa, ''))) >= 3)
);
create index ix_fechamento_turno_loja on fechamento_turno (loja_id, fechado_em desc);

-- O fechamento é imutável.
create function fechamento_turno_protegido() returns trigger as $$
begin
    raise exception 'O registro % é imutável', tg_table_name;
end;
$$ language plpgsql;
create trigger tg_fechamento_turno_protegido before update or delete on fechamento_turno
    for each row execute function fechamento_turno_protegido();

-- Turno fechado não recebe novos movimentos (venda, suprimento, sangria), mesmo por outro caminho que a API.
create function caixa_movimento_turno_aberto() returns trigger as $$
begin
    if exists (select 1 from turno_caixa where id = new.turno_id and loja_id = new.loja_id and status <> 'ABERTO') then
        raise exception 'O turno está fechado e não aceita novos movimentos';
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_caixa_movimento_turno_aberto before insert on caixa_movimento
    for each row execute function caixa_movimento_turno_aberto();
