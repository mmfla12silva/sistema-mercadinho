-- FISC-01: ciclo do documento fiscal vinculado à venda, independente do emissor (que depende da descoberta DISC-02).
-- Há no máximo um documento por venda: reprocessar nunca cria outro. `correlacao` é a referência única enviada ao
-- emissor e usada para consultar o estado após retorno incerto, antes de qualquer novo envio.
create table fiscal_documento (
    id              uuid primary key,
    loja_id         uuid         not null references loja (id),
    venda_id        uuid         not null,
    correlacao      varchar(64)  not null,
    -- PENDENTE: ainda não enviado; ENVIANDO/CANCELANDO: envio em curso (ou interrompido: tratado como incerto);
    -- INCERTO/CANCELAMENTO_INCERTO: retorno perdido, exige consulta; REJEITADO: o emissor recusou a emissão.
    situacao        varchar(20)  not null check (situacao in ('PENDENTE', 'ENVIANDO', 'AUTORIZADO', 'REJEITADO',
                                  'INCERTO', 'CANCELANDO', 'CANCELAMENTO_INCERTO', 'CANCELADO')),
    numero_fiscal   varchar(40),
    chave_acesso    varchar(60),
    protocolo       varchar(60),
    motivo          varchar(300),
    tentativas      integer      not null default 0 check (tentativas >= 0),
    ultimo_envio_em timestamptz,
    criado_em       timestamptz  not null default now(),
    atualizado_em   timestamptz  not null default now(),
    unique (id, loja_id),
    unique (loja_id, venda_id),
    unique (loja_id, correlacao),
    foreign key (venda_id, loja_id) references venda (id, loja_id)
);

-- Eventos imutáveis do documento: envio, consulta, reconciliação e cancelamento, com operador e resultado.
create table fiscal_evento (
    id           uuid primary key,
    loja_id      uuid         not null references loja (id),
    documento_id uuid         not null,
    operador_id  uuid         references usuario (id),
    tipo         varchar(20)  not null check (tipo in ('ENVIO', 'CONSULTA', 'CANCELAMENTO')),
    resultado    varchar(20)  not null,
    detalhe      varchar(300),
    criado_em    timestamptz  not null default now(),
    foreign key (documento_id, loja_id) references fiscal_documento (id, loja_id)
);
create index ix_fiscal_evento_documento on fiscal_evento (documento_id, criado_em);

create function fiscal_evento_imutavel() returns trigger language plpgsql as $$
begin
    raise exception 'Eventos fiscais são imutáveis';
end $$;
create trigger trg_fiscal_evento_imutavel before update or delete on fiscal_evento
    for each row execute function fiscal_evento_imutavel();

-- O documento nunca é apagado nem muda de venda ou correlação.
create function fiscal_documento_protegido() returns trigger language plpgsql as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'Documento fiscal não pode ser apagado';
    end if;
    if new.venda_id <> old.venda_id or new.correlacao <> old.correlacao or new.loja_id <> old.loja_id then
        raise exception 'Venda e correlação do documento fiscal são imutáveis';
    end if;
    return new;
end $$;
create trigger trg_fiscal_documento_protegido before update or delete on fiscal_documento
    for each row execute function fiscal_documento_protegido();
