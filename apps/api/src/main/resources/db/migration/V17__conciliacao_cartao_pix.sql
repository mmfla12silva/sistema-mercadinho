-- FIN-02: conciliação de cartão e Pix com extratos de adquirente ou PSP. O arquivo importado vira transações externas
-- (bruto, taxa, líquido, datas) comparadas, por loja, meio e referência, com os pagamentos (V7) e as restituições (V8)
-- do PDV. Nada aqui altera venda, estoque ou caixa: a conciliação só lê o PDV e registra o resultado.

-- Um arquivo por conteúdo: a impressão (SHA-256 do texto normalizado) é única por loja, então importar o mesmo
-- arquivo duas vezes não duplica lançamentos, mesmo com outro nome.
create table conciliacao_arquivo (
    id           uuid primary key,
    loja_id      uuid         not null references loja (id),
    adquirente   varchar(40)  not null check (length(trim(adquirente)) >= 2),
    nome_arquivo varchar(120),
    impressao    varchar(64)  not null,
    operador_id  uuid         not null references usuario (id),
    linhas       integer      not null check (linhas > 0),
    criado_em    timestamptz  not null default now(),
    unique (id, loja_id),
    unique (loja_id, impressao)
);

-- Transação externa. `valor_liquido` = bruto - taxa. Status:
--   CONCILIADA: existe no PDV com o mesmo valor;
--   PENDENTE:   há divergência (`divergencia`): SEM_REGISTRO (confirmada fora e sem venda/estorno no PDV, ex.: timeout
--               da venda) ou VALOR_DIFERENTE; continua visível até ser conciliada pelo reprocessamento ou resolvida;
--   RESOLVIDA:  encerrada com motivo, operador e data em `conciliacao_resolucao`.
create table conciliacao_transacao (
    id                 uuid primary key,
    loja_id            uuid          not null references loja (id),
    arquivo_id         uuid          not null,
    linha              integer       not null check (linha > 0),
    tipo               varchar(8)    not null check (tipo in ('VENDA', 'ESTORNO')),
    meio               varchar(15)   not null check (meio in ('CARTAO_DEBITO', 'CARTAO_CREDITO', 'PIX')),
    referencia_externa varchar(80)   not null check (length(trim(referencia_externa)) >= 1),
    data_transacao     date          not null,
    data_credito       date,
    valor_bruto        numeric(14,2) not null check (valor_bruto > 0),
    taxa               numeric(14,2) not null check (taxa >= 0 and taxa <= valor_bruto),
    valor_liquido      numeric(14,2) not null,
    status             varchar(10)   not null check (status in ('CONCILIADA', 'PENDENTE', 'RESOLVIDA')),
    divergencia        varchar(15)   check (divergencia in ('SEM_REGISTRO', 'VALOR_DIFERENTE')),
    -- valor do pagamento ou da restituição encontrado no PDV e a venda de origem, quando existem
    valor_sistema      numeric(14,2),
    venda_id           uuid,
    atualizado_em      timestamptz   not null default now(),
    unique (id, loja_id),
    foreign key (arquivo_id, loja_id) references conciliacao_arquivo (id, loja_id),
    foreign key (venda_id, loja_id) references venda (id, loja_id),
    check (valor_liquido = valor_bruto - taxa),
    check ((status = 'CONCILIADA') = (divergencia is null))
);
-- A mesma transação externa nunca entra duas vezes, nem por arquivos diferentes que se sobrepõem.
create unique index ux_conciliacao_transacao_ref
    on conciliacao_transacao (loja_id, tipo, meio, lower(referencia_externa));
create index ix_conciliacao_transacao_status on conciliacao_transacao (loja_id, status, data_transacao);
create index ix_conciliacao_transacao_arquivo on conciliacao_transacao (arquivo_id);

-- Resolução auditada de divergência: quem, quando, por quê e o estado que foi encerrado. Só se acrescenta.
create table conciliacao_resolucao (
    id            uuid primary key,
    loja_id       uuid          not null references loja (id),
    transacao_id  uuid          not null,
    acao          varchar(30)   not null check (acao in ('ACEITAR_DIVERGENCIA', 'ESTORNADA_EXTERNAMENTE')),
    motivo        varchar(300)  not null check (length(trim(motivo)) >= 3),
    operador_id   uuid          not null references usuario (id),
    divergencia   varchar(15)   not null,
    valor_sistema numeric(14,2),
    criado_em     timestamptz   not null default now(),
    unique (transacao_id),
    foreign key (transacao_id, loja_id) references conciliacao_transacao (id, loja_id)
);

create trigger tg_conciliacao_arquivo_imutavel before update or delete on conciliacao_arquivo
    for each row execute function registro_imutavel();
create trigger tg_conciliacao_resolucao_imutavel before update or delete on conciliacao_resolucao
    for each row execute function registro_imutavel();
