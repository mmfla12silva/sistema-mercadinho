-- CFG-01: configuração da loja (política de alçadas e fiado), terminais e meios de pagamento. Tudo por loja.
-- Loja sem linha em loja_politica usa os valores padrão (versão 0); a primeira gravação cria a linha.

-- Novas permissões. LOJA_CONFIGURAR: gerente autorizado configura a própria loja. ALCADA_SUPERIOR: aprovar
-- estornos e ajustes acima da alçada configurada; só o Administrador a recebe por padrão. Perfis padrão já
-- existentes recebem aqui; lojas novas recebem por PerfisPadrao.
insert into perfil_permissao (perfil_id, permissao)
select id, 'LOJA_CONFIGURAR' from perfil
where padrao and nome in ('Administrador', 'Gerente')
on conflict do nothing;
insert into perfil_permissao (perfil_id, permissao)
select id, 'ALCADA_SUPERIOR' from perfil
where padrao and nome = 'Administrador'
on conflict do nothing;

create table loja_politica (
    loja_id                    uuid primary key references loja (id),
    -- cada gravação incrementa a versão; o cliente envia a versão que viu (controle de edição concorrente)
    versao                     integer       not null check (versao >= 1),
    -- desconto até este percentual do subtotal dispensa a aprovação do gerente; acima dele, exige DESCONTO_APROVAR
    desconto_limite_percentual numeric(5,2)  not null check (desconto_limite_percentual between 0 and 100),
    -- sangria até este valor é lançada na hora; acima dele fica pendente de CAIXA_AUTORIZAR
    sangria_limite             numeric(14,2) not null check (sangria_limite >= 0),
    -- estorno e ajuste de estoque acima do valor exigem ALCADA_SUPERIOR; nulo = sem alçada superior
    estorno_limite             numeric(14,2) check (estorno_limite >= 0),
    ajuste_limite              numeric(14,2) check (ajuste_limite >= 0),
    -- prazo padrão do fiado (15 ou 30 dias). A referência do vencimento segue pendente de decisão da loja (#24).
    fiado_prazo_dias           smallint      not null check (fiado_prazo_dias in (15, 30)),
    -- com verdadeiro, só terminal cadastrado e ativo abre turno
    exigir_terminal_cadastrado boolean       not null,
    atualizada_em              timestamptz   not null default now(),
    atualizada_por             uuid          not null references usuario (id)
);

-- Histórico imutável: uma linha por versão gravada, para saber qual regra valia em cada data.
create table loja_politica_historico (
    id                         uuid primary key,
    loja_id                    uuid          not null references loja (id),
    versao                     integer       not null,
    desconto_limite_percentual numeric(5,2)  not null,
    sangria_limite             numeric(14,2) not null,
    estorno_limite             numeric(14,2),
    ajuste_limite              numeric(14,2),
    fiado_prazo_dias           smallint      not null,
    exigir_terminal_cadastrado boolean       not null,
    alterada_em                timestamptz   not null default now(),
    alterada_por               uuid          not null references usuario (id),
    unique (loja_id, versao)
);
create trigger tg_loja_politica_historico_imutavel before update or delete on loja_politica_historico
    for each row execute function registro_imutavel();

-- Meio de pagamento por loja. Sem linha, o meio está habilitado (padrão: todos).
create table loja_meio_pagamento (
    loja_id       uuid        not null references loja (id),
    meio          varchar(15) not null check (meio in ('DINHEIRO', 'CARTAO_DEBITO', 'CARTAO_CREDITO', 'PIX')),
    ativo         boolean     not null,
    atualizado_em timestamptz not null default now(),
    atualizado_por uuid       not null references usuario (id),
    primary key (loja_id, meio)
);

create table terminal (
    id         uuid primary key,
    loja_id    uuid         not null references loja (id),
    codigo     varchar(40)  not null check (length(trim(codigo)) >= 1),
    nome       varchar(80)  not null check (length(trim(nome)) >= 1),
    ativo      boolean      not null default true,
    criado_em  timestamptz  not null default now(),
    unique (id, loja_id)
);
create unique index ux_terminal_codigo on terminal (loja_id, lower(codigo));

-- Ajuste de estoque pendente mantém a regra do momento do registro: a exigência de alçada superior é gravada
-- no pedido e não muda se a política for alterada depois (assim como a sangria pendente já guarda exigiu_autorizacao).
alter table ajuste_estoque add column exige_alcada_superior boolean not null default false;

create or replace function ajuste_estoque_protegido() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O registro % é imutável e não pode ser alterado nem apagado', tg_table_name;
    end if;
    if old.status <> 'PENDENTE' then
        raise exception 'O registro % já decidido é imutável e não pode ser alterado nem apagado', tg_table_name;
    end if;
    if (new.id, new.loja_id, new.chave_operacao, new.impressao, new.tipo, new.produto_id, new.saldo_sistema,
        new.quantidade_contada, new.variacao, new.motivo, new.solicitante_id, new.criado_em, new.exige_alcada_superior)
       is distinct from
       (old.id, old.loja_id, old.chave_operacao, old.impressao, old.tipo, old.produto_id, old.saldo_sistema,
        old.quantidade_contada, old.variacao, old.motivo, old.solicitante_id, old.criado_em, old.exige_alcada_superior) then
        raise exception 'Os dados do pedido de % não podem ser alterados', tg_table_name;
    end if;
    return new;
end;
$$ language plpgsql;
