-- CX-01: turno de caixa por terminal, fundo inicial, suprimentos e sangrias com regra de autorização.
-- O saldo do turno é sempre a soma dos movimentos CONFIRMADOS (fundo e suprimentos somam, sangrias subtraem).

-- Nova permissão: autorizar sangrias acima do limite. Perfis padrão já existentes recebem aqui;
-- lojas novas recebem por PerfisPadrao.
insert into perfil_permissao (perfil_id, permissao)
select id, 'CAIXA_AUTORIZAR' from perfil
where padrao and nome in ('Administrador', 'Gerente')
on conflict do nothing;

create table turno_caixa (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    chave_operacao varchar(80)   not null,
    impressao      varchar(64)   not null,
    terminal       varchar(40)   not null check (length(trim(terminal)) >= 1),
    operador_id    uuid          not null references usuario (id),
    status         varchar(10)   not null default 'ABERTO' check (status in ('ABERTO', 'FECHADO')),
    fundo_inicial  numeric(14,2) not null check (fundo_inicial >= 0),
    aberto_em      timestamptz   not null default now(),
    fechado_em     timestamptz,
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    check ((status = 'FECHADO') = (fechado_em is not null))
);
-- Regra de turno: no máximo um turno aberto por terminal e um por operador. O banco garante, inclusive
-- para aberturas simultâneas.
create unique index ux_turno_terminal_aberto on turno_caixa (loja_id, lower(terminal)) where status = 'ABERTO';
create unique index ux_turno_operador_aberto on turno_caixa (loja_id, operador_id) where status = 'ABERTO';
create index ix_turno_caixa_loja on turno_caixa (loja_id, aberto_em desc);

create table caixa_movimento (
    id                uuid primary key,
    loja_id           uuid          not null references loja (id),
    turno_id          uuid          not null,
    tipo              varchar(14)   not null check (tipo in ('FUNDO_INICIAL', 'SUPRIMENTO', 'SANGRIA')),
    status            varchar(10)   not null check (status in ('CONFIRMADO', 'PENDENTE', 'REJEITADO')),
    valor             numeric(14,2) not null check (valor >= 0),
    motivo            varchar(200),
    chave_operacao    varchar(80),
    impressao         varchar(64),
    operador_id       uuid          not null references usuario (id),
    exigiu_autorizacao boolean      not null default false,
    autorizador_id    uuid references usuario (id),
    decidido_em       timestamptz,
    decisao_motivo    varchar(200),
    saldo_antes       numeric(14,2),
    saldo_depois      numeric(14,2),
    criado_em         timestamptz   not null default now(),
    unique (id, loja_id),
    foreign key (turno_id, loja_id) references turno_caixa (id, loja_id),
    check (tipo = 'FUNDO_INICIAL' or (valor > 0 and length(trim(coalesce(motivo, ''))) >= 3)),
    check (tipo = 'FUNDO_INICIAL' or (chave_operacao is not null and impressao is not null)),
    check (tipo = 'SANGRIA' or (not exigiu_autorizacao and status = 'CONFIRMADO')),
    -- confirmado tem impacto no saldo registrado; pendente e rejeitado não têm
    check ((status = 'CONFIRMADO') = (saldo_antes is not null and saldo_depois is not null)),
    -- quem decidiu fica registrado: toda sangria que exigiu autorização, aprovada ou rejeitada
    check ((exigiu_autorizacao and status <> 'PENDENTE') = (autorizador_id is not null and decidido_em is not null)),
    check (status <> 'REJEITADO' or exigiu_autorizacao)
);
create unique index ux_caixa_movimento_chave on caixa_movimento (loja_id, chave_operacao) where chave_operacao is not null;
create unique index ux_caixa_movimento_fundo on caixa_movimento (turno_id) where tipo = 'FUNDO_INICIAL';
create index ix_caixa_movimento_turno on caixa_movimento (turno_id, criado_em);
create index ix_caixa_movimento_loja_status on caixa_movimento (loja_id, status, criado_em desc);

-- Turno: depois de aberto só muda o fechamento (CX-02); nunca é apagado.
create function turno_caixa_protegido() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O registro % é imutável e não pode ser apagado', tg_table_name;
    end if;
    if old.status = 'FECHADO' then
        raise exception 'O registro % fechado é imutável', tg_table_name;
    end if;
    if (new.id, new.loja_id, new.chave_operacao, new.impressao, new.terminal, new.operador_id, new.fundo_inicial, new.aberto_em)
       is distinct from
       (old.id, old.loja_id, old.chave_operacao, old.impressao, old.terminal, old.operador_id, old.fundo_inicial, old.aberto_em) then
        raise exception 'Os dados de abertura do % não podem ser alterados', tg_table_name;
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_turno_caixa_protegido before update or delete on turno_caixa
    for each row execute function turno_caixa_protegido();

-- Movimento: só uma sangria pendente pode receber a decisão; depois disso, e nos dados do pedido, nada muda.
create function caixa_movimento_protegido() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O registro % é imutável e não pode ser apagado', tg_table_name;
    end if;
    if old.status <> 'PENDENTE' then
        raise exception 'O registro % já decidido é imutável', tg_table_name;
    end if;
    if (new.id, new.loja_id, new.turno_id, new.tipo, new.valor, new.motivo, new.chave_operacao, new.impressao,
        new.operador_id, new.exigiu_autorizacao, new.criado_em)
       is distinct from
       (old.id, old.loja_id, old.turno_id, old.tipo, old.valor, old.motivo, old.chave_operacao, old.impressao,
        old.operador_id, old.exigiu_autorizacao, old.criado_em) then
        raise exception 'Os dados do pedido de % não podem ser alterados', tg_table_name;
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_caixa_movimento_protegido before update or delete on caixa_movimento
    for each row execute function caixa_movimento_protegido();
