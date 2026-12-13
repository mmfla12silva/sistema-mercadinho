-- FIN-04: fechamento financeiro, classificação de despesas, política de custo e margem gerencial.
-- O fechamento guarda uma fotografia imutável da apuração (competência x caixa, conferências e margem). Depois dele,
-- lançamentos diretos com data dentro do período são recusados pela API; correções entram como ajustes auditados.

-- FECHAMENTO_FINANCEIRO fecha o período, define o critério de custo e lança ajustes; FECHAMENTO_REABRIR reabre.
-- Perfis padrão existentes recebem aqui; lojas novas, por PerfisPadrao (reabrir fica só com o Administrador).
insert into perfil_permissao (perfil_id, permissao)
select id, 'FECHAMENTO_FINANCEIRO' from perfil
where padrao and nome in ('Administrador', 'Gerente')
on conflict do nothing;
insert into perfil_permissao (perfil_id, permissao)
select id, 'FECHAMENTO_REABRIR' from perfil
where padrao and nome = 'Administrador'
on conflict do nothing;

-- Competência da despesa (o mês a que ela pertence, que pode diferir do vencimento e do pagamento). Despesas
-- anteriores ficam sem valor e usam a data de criação no fuso da loja. A tabela segue imutável por gatilho: acrescentar
-- uma coluna não altera linhas.
alter table conta_pagar add column competencia date;

-- Critério de custo da mercadoria vendida, definido com o responsável da loja. Sem valor, a margem não é calculada
-- e o fechamento é recusado: a API não assume uma decisão de negócio ainda não tomada.
create table financeiro_politica (
    loja_id        uuid primary key references loja (id),
    criterio_custo varchar(20) check (criterio_custo in ('CUSTO_MEDIO', 'ULTIMA_COMPRA')),
    atualizado_por uuid not null references usuario (id),
    atualizado_em  timestamptz not null default now()
);

-- Classe de cada categoria de despesa. Categoria sem classe impede o fechamento. A chave é a categoria sem espaços
-- nas pontas e em minúsculas; a categoria vazia (despesa sem categoria) também precisa de classe.
create table financeiro_despesa_classe (
    loja_id        uuid         not null references loja (id),
    categoria      varchar(40)  not null,
    classe         varchar(20)  not null check (classe in ('OPERACIONAL', 'ADMINISTRATIVA', 'FINANCEIRA', 'TRIBUTARIA', 'OUTRA')),
    atualizado_por uuid         not null references usuario (id),
    atualizado_em  timestamptz  not null default now(),
    primary key (loja_id, categoria)
);

create table fechamento_financeiro (
    id                  uuid primary key,
    loja_id             uuid          not null references loja (id),
    numero              integer       not null,
    de                  date          not null,
    ate                 date          not null,
    status              varchar(10)   not null default 'FECHADO' check (status in ('FECHADO', 'REABERTO')),
    criterio_custo      varchar(20)   not null check (criterio_custo in ('CUSTO_MEDIO', 'ULTIMA_COMPRA')),
    justificativa       varchar(300)  not null check (length(trim(justificativa)) >= 10),
    divergencias_aceitas boolean      not null default false,
    chave_operacao      varchar(80)   not null,
    impressao           varchar(64)   not null,
    -- fotografia completa da apuração no momento do fechamento (imutável)
    apuracao            jsonb         not null,
    receita_liquida     numeric(14,2) not null,
    custo_mercadoria    numeric(14,2) not null,
    lucro_bruto         numeric(14,2) not null,
    resultado           numeric(14,2) not null,
    fechado_por         uuid          not null references usuario (id),
    fechado_em          timestamptz   not null default now(),
    reaberto_por        uuid references usuario (id),
    reaberto_em         timestamptz,
    reabertura_justificativa varchar(300),
    reabertura_chave    varchar(80),
    reabertura_impressao varchar(64),
    unique (id, loja_id),
    unique (loja_id, numero),
    unique (loja_id, chave_operacao),
    check (de <= ate),
    check (ate - de <= 365),
    check ((status = 'REABERTO') = (reaberto_por is not null and reaberto_em is not null
                                    and reabertura_justificativa is not null and reabertura_chave is not null)),
    check (reabertura_justificativa is null or length(trim(reabertura_justificativa)) >= 10)
);
create unique index ux_fechamento_reabertura_chave on fechamento_financeiro (loja_id, reabertura_chave)
    where reabertura_chave is not null;
create index ix_fechamento_periodo on fechamento_financeiro (loja_id, de, ate) where status = 'FECHADO';

-- A fotografia e os dados do fechamento nunca mudam; só a reabertura pode preencher as colunas de reabertura e
-- trocar o status de FECHADO para REABERTO. Nada é apagado.
create function fechamento_financeiro_protegido() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O fechamento financeiro não pode ser apagado';
    end if;
    if old.status <> 'FECHADO' or new.status <> 'REABERTO' then
        raise exception 'O fechamento financeiro só pode ser reaberto, uma vez';
    end if;
    if (new.id, new.loja_id, new.numero, new.de, new.ate, new.criterio_custo, new.justificativa,
        new.divergencias_aceitas, new.chave_operacao, new.impressao, new.apuracao, new.receita_liquida,
        new.custo_mercadoria, new.lucro_bruto, new.resultado, new.fechado_por, new.fechado_em)
       is distinct from
       (old.id, old.loja_id, old.numero, old.de, old.ate, old.criterio_custo, old.justificativa,
        old.divergencias_aceitas, old.chave_operacao, old.impressao, old.apuracao, old.receita_liquida,
        old.custo_mercadoria, old.lucro_bruto, old.resultado, old.fechado_por, old.fechado_em) then
        raise exception 'Os dados do fechamento financeiro não podem ser alterados';
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_fechamento_financeiro_protegido before update or delete on fechamento_financeiro
    for each row execute function fechamento_financeiro_protegido();

-- Ajuste auditado posterior ao fechamento: o valor entra na apuração do período em que foi lançado (data_lancamento),
-- ligado ao fechamento que corrige. Imutável; um erro no ajuste se corrige com outro ajuste.
create table fechamento_financeiro_ajuste (
    id              uuid primary key,
    loja_id         uuid          not null references loja (id),
    fechamento_id   uuid          not null,
    -- RECEITA aumenta a receita; as demais classes aumentam custo ou despesa (valor negativo reduz)
    classe          varchar(30)   not null check (classe in ('RECEITA', 'CUSTO_MERCADORIA', 'TAXA', 'PERDA',
                        'DESPESA_OPERACIONAL', 'DESPESA_ADMINISTRATIVA', 'DESPESA_FINANCEIRA', 'DESPESA_TRIBUTARIA',
                        'DESPESA_OUTRA')),
    valor           numeric(14,2) not null check (valor <> 0),
    descricao       varchar(120)  not null check (length(trim(descricao)) >= 3),
    justificativa   varchar(300)  not null check (length(trim(justificativa)) >= 10),
    data_lancamento date          not null,
    chave_operacao  varchar(80)   not null,
    impressao       varchar(64)   not null,
    operador_id     uuid          not null references usuario (id),
    criado_em       timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    foreign key (fechamento_id, loja_id) references fechamento_financeiro (id, loja_id)
);
create index ix_fechamento_ajuste_data on fechamento_financeiro_ajuste (loja_id, data_lancamento);
create index ix_fechamento_ajuste_fechamento on fechamento_financeiro_ajuste (fechamento_id);
create trigger tg_fechamento_ajuste_imutavel before update or delete on fechamento_financeiro_ajuste
    for each row execute function registro_imutavel();
