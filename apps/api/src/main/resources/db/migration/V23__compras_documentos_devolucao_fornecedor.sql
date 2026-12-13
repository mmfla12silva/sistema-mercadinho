-- COM-02: conferência documental de compras (pedido x documento do fornecedor x entrega física) e devolução ao
-- fornecedor com ajuste de estoque e crédito financeiro. Tudo por loja.
-- Entrada manual hoje; `origem = 'XML'` fica prevista para a importação, que depende de validação no piloto.
-- Documento, divergências, devoluções e créditos são imutáveis (a correção é um novo lançamento). Só a situação do
-- documento e os acumulados dos seus itens mudam, pela API e sob bloqueio da linha do documento.

-- retorno-compativel: apenas amplia a lista de tipos aceitos em estoque_movimento; a versão anterior só grava os
-- tipos que já existiam, que continuam válidos.
alter table estoque_movimento drop constraint estoque_movimento_tipo_check;
alter table estoque_movimento add constraint estoque_movimento_tipo_check
    check (tipo in ('ENTRADA_RECEBIMENTO', 'VENDA', 'DEVOLUCAO_CLIENTE', 'PERDA', 'AJUSTE', 'CARGA_INICIAL',
                    'DEVOLUCAO_FORNECEDOR'));

create table documento_compra (
    id                   uuid primary key,
    loja_id              uuid          not null references loja (id),
    fornecedor_id        uuid          not null,
    -- identificação do documento do fornecedor; número sem zeros à esquerda e série em maiúsculas
    numero               varchar(30)   not null check (length(numero) > 0),
    serie                varchar(10)   not null default '',
    chave_acesso         varchar(44)   check (chave_acesso is null or chave_acesso ~ '^[0-9]{44}$'),
    origem               varchar(10)   not null default 'MANUAL' check (origem in ('MANUAL', 'XML')),
    emissao              date          not null,
    valor_total          numeric(14,2) not null check (valor_total > 0),
    pedido_compra_id     uuid,
    observacao           varchar(200),
    -- REGISTRADO -> CONFERIDO (entrega física conferida e entrada de estoque lançada)
    status               varchar(12)   not null default 'REGISTRADO' check (status in ('REGISTRADO', 'CONFERIDO')),
    impressao            varchar(64)   not null,
    conferencia_impressao varchar(64),
    recebimento_id       uuid,
    conta_pagar_id       uuid,
    criado_por           uuid          not null references usuario (id),
    criado_em            timestamptz   not null default now(),
    conferido_por        uuid references usuario (id),
    conferido_em         timestamptz,
    unique (id, loja_id),
    foreign key (fornecedor_id, loja_id) references fornecedor (id, loja_id),
    foreign key (pedido_compra_id, loja_id) references pedido_compra (id, loja_id),
    foreign key (recebimento_id, loja_id) references recebimento (id, loja_id),
    foreign key (conta_pagar_id, loja_id) references conta_pagar (id, loja_id),
    check ((status = 'CONFERIDO') = (conferido_em is not null))
);
-- O mesmo documento do mesmo fornecedor entra uma única vez, mesmo sob requisições simultâneas.
create unique index ux_documento_compra_numero on documento_compra (loja_id, fornecedor_id, lower(numero), lower(serie));
create unique index ux_documento_compra_chave on documento_compra (loja_id, chave_acesso) where chave_acesso is not null;
-- Uma entrada de estoque e uma obrigação por documento.
create unique index ux_documento_compra_recebimento on documento_compra (recebimento_id) where recebimento_id is not null;
create unique index ux_documento_compra_conta on documento_compra (conta_pagar_id) where conta_pagar_id is not null;
create index ix_documento_compra_loja on documento_compra (loja_id, criado_em desc);
create index ix_documento_compra_pedido on documento_compra (pedido_compra_id);

create table documento_compra_item (
    id                  uuid primary key,
    loja_id             uuid          not null references loja (id),
    documento_id        uuid          not null,
    produto_id          uuid          not null,
    quantidade          numeric(14,3) not null check (quantidade > 0),
    custo_unitario      numeric(14,4) not null check (custo_unitario >= 0),
    valor               numeric(14,2) not null check (valor >= 0),
    -- preenchidos na conferência; a devolução acumula em quantidade_devolvida sob bloqueio do documento
    pedido_item_id      uuid,
    quantidade_entregue numeric(14,3) check (quantidade_entregue is null or quantidade_entregue >= 0),
    recebimento_item_id uuid,
    quantidade_devolvida numeric(14,3) not null default 0 check (quantidade_devolvida >= 0),
    unique (id, loja_id),
    unique (documento_id, produto_id),
    foreign key (documento_id, loja_id) references documento_compra (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id),
    foreign key (pedido_item_id, loja_id) references pedido_compra_item (id, loja_id),
    foreign key (recebimento_item_id, loja_id) references recebimento_item (id, loja_id),
    check (quantidade_devolvida <= coalesce(quantidade_entregue, 0))
);
create index ix_documento_compra_item_doc on documento_compra_item (documento_id);

-- Divergências entre pedido, documento e entrega, gravadas na conferência com a justificativa do operador.
create table documento_compra_divergencia (
    id                  uuid primary key,
    loja_id             uuid          not null references loja (id),
    documento_id        uuid          not null,
    documento_item_id   uuid,
    tipo                varchar(32)   not null check (tipo in ('QUANTIDADE_DOCUMENTO_PEDIDO', 'CUSTO_DOCUMENTO_PEDIDO',
                                                              'ITEM_FORA_DO_PEDIDO', 'QUANTIDADE_ENTREGA_DOCUMENTO',
                                                              'TOTAL_DOCUMENTO')),
    esperado            numeric(14,4),
    encontrado          numeric(14,4),
    justificativa       varchar(200)  not null check (length(trim(justificativa)) >= 3),
    operador_id         uuid          not null references usuario (id),
    criado_em           timestamptz   not null default now(),
    foreign key (documento_id, loja_id) references documento_compra (id, loja_id),
    foreign key (documento_item_id, loja_id) references documento_compra_item (id, loja_id)
);
create index ix_documento_compra_divergencia_doc on documento_compra_divergencia (documento_id);

create table devolucao_fornecedor (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    chave_operacao varchar(80)   not null,
    impressao      varchar(64)   not null,
    documento_id   uuid          not null,
    fornecedor_id  uuid          not null,
    motivo         varchar(20)   not null check (motivo in ('DEFEITO', 'VALIDADE', 'AVARIA', 'ENTREGA_ERRADA', 'EXCESSO', 'OUTRO')),
    observacao     varchar(200),
    valor_total    numeric(14,2) not null check (valor_total > 0),
    operador_id    uuid          not null references usuario (id),
    criado_em      timestamptz   not null default now(),
    unique (id, loja_id),
    unique (loja_id, chave_operacao),
    foreign key (documento_id, loja_id) references documento_compra (id, loja_id),
    foreign key (fornecedor_id, loja_id) references fornecedor (id, loja_id)
);
create index ix_devolucao_fornecedor_doc on devolucao_fornecedor (documento_id);

create table devolucao_fornecedor_item (
    id                uuid primary key,
    loja_id           uuid          not null references loja (id),
    devolucao_id      uuid          not null,
    documento_item_id uuid          not null,
    produto_id        uuid          not null,
    quantidade        numeric(14,3) not null check (quantidade > 0),
    custo_unitario    numeric(14,4) not null check (custo_unitario >= 0),
    valor             numeric(14,2) not null check (valor >= 0),
    unique (id, loja_id),
    foreign key (devolucao_id, loja_id) references devolucao_fornecedor (id, loja_id),
    foreign key (documento_item_id, loja_id) references documento_compra_item (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_devolucao_fornecedor_item_dev on devolucao_fornecedor_item (devolucao_id);

-- Crédito com o fornecedor: um lançamento por devolução, ligado ao documento e, se existir, à obrigação gerada por
-- ele. Não altera parcelas nem baixas de contas a pagar; a compensação do crédito num pagamento é feita à parte.
create table fornecedor_credito (
    id             uuid primary key,
    loja_id        uuid          not null references loja (id),
    fornecedor_id  uuid          not null,
    devolucao_id   uuid          not null,
    documento_id   uuid          not null,
    conta_pagar_id uuid,
    valor          numeric(14,2) not null check (valor > 0),
    criado_em      timestamptz   not null default now(),
    unique (devolucao_id),
    foreign key (fornecedor_id, loja_id) references fornecedor (id, loja_id),
    foreign key (devolucao_id, loja_id) references devolucao_fornecedor (id, loja_id),
    foreign key (documento_id, loja_id) references documento_compra (id, loja_id),
    foreign key (conta_pagar_id, loja_id) references conta_pagar (id, loja_id)
);
create index ix_fornecedor_credito_forn on fornecedor_credito (loja_id, fornecedor_id, criado_em desc);

create trigger tg_documento_compra_divergencia_imutavel before update or delete on documento_compra_divergencia
    for each row execute function registro_imutavel();
create trigger tg_devolucao_fornecedor_imutavel before update or delete on devolucao_fornecedor
    for each row execute function registro_imutavel();
create trigger tg_devolucao_fornecedor_item_imutavel before update or delete on devolucao_fornecedor_item
    for each row execute function registro_imutavel();
create trigger tg_fornecedor_credito_imutavel before update or delete on fornecedor_credito
    for each row execute function registro_imutavel();

-- Documento: identificação, valores e vínculos não mudam depois do registro; só a situação, a conferência e os
-- vínculos de entrada e obrigação (preenchidos uma vez) podem ser gravados. Nada é apagado.
create function documento_compra_protegido() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O documento de compra não pode ser apagado';
    end if;
    if (new.id, new.loja_id, new.fornecedor_id, new.numero, new.serie, new.chave_acesso, new.origem, new.emissao,
        new.valor_total, new.pedido_compra_id, new.impressao)
       is distinct from (old.id, old.loja_id, old.fornecedor_id, old.numero, old.serie, old.chave_acesso, old.origem,
                         old.emissao, old.valor_total, old.pedido_compra_id, old.impressao) then
        raise exception 'A identificação e os valores do documento de compra não podem ser alterados';
    end if;
    if (old.recebimento_id is not null and new.recebimento_id is distinct from old.recebimento_id)
       or (old.conta_pagar_id is not null and new.conta_pagar_id is distinct from old.conta_pagar_id)
       or (old.status = 'CONFERIDO' and new.status <> 'CONFERIDO') then
        raise exception 'Entrada, obrigação e conferência do documento de compra não podem ser desfeitas';
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_documento_compra_protegido before update or delete on documento_compra
    for each row execute function documento_compra_protegido();

create function documento_compra_item_protegido() returns trigger as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'O item do documento de compra não pode ser apagado';
    end if;
    if (new.id, new.loja_id, new.documento_id, new.produto_id, new.quantidade, new.custo_unitario, new.valor)
       is distinct from (old.id, old.loja_id, old.documento_id, old.produto_id, old.quantidade, old.custo_unitario,
                         old.valor)
       or new.quantidade_devolvida < old.quantidade_devolvida then
        raise exception 'Quantidade, custo e valor do item do documento de compra não podem ser alterados';
    end if;
    return new;
end;
$$ language plpgsql;
create trigger tg_documento_compra_item_protegido before update or delete on documento_compra_item
    for each row execute function documento_compra_item_protegido();
