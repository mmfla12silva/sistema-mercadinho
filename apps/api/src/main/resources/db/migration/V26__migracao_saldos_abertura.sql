-- MIG-02: migração e reconciliação dos saldos financeiros de abertura (fiado antigo, contas a pagar e créditos).
-- Cada carga confirmada é única por loja (chave e conteúdo), registra todas as linhas (inclusive as segregadas e as com
-- erro) e cria os títulos em aberto como saldo de abertura: conta a receber de origem FIADO sem venda e conta a pagar de
-- origem ABERTURA. Esses títulos nunca entram em venda, compra recebida nem despesa do período: o fechamento só os vê
-- como recebimento ou pagamento quando forem baixados.

-- Permissões: a migração usa FINANCEIRO_GERENCIAR (importar) e FINANCEIRO_CONSULTAR (consultar), já existentes.

create table abertura_carga (
    id                uuid primary key,
    loja_id           uuid          not null references loja (id),
    chave_carga       varchar(80)   not null,
    impressao         varchar(64)   not null,
    arquivo_nome      varchar(120),
    -- de onde vieram os dados (sistema ou caderneta anterior) e a data de corte dos saldos
    origem_dados      varchar(120)  not null check (length(trim(origem_dados)) >= 3),
    data_corte        date          not null,
    -- total do relatório de origem, quando informado, para conferir contra a soma das linhas
    controle_receber  numeric(14,2),
    controle_pagar    numeric(14,2),
    controle_credito  numeric(14,2),
    operador_id       uuid          not null references usuario (id),
    total_linhas      integer       not null,
    importados        integer       not null,
    registrados       integer       not null,
    existentes        integer       not null,
    segregados        integer       not null,
    linhas_com_erro   integer       not null,
    criado_em         timestamptz   not null default now(),
    unique (id, loja_id),
    -- a mesma chave, ou o mesmo conteúdo, nunca gera uma segunda carga na loja
    unique (loja_id, chave_carga),
    unique (loja_id, impressao)
);

create table abertura_titulo (
    id               uuid primary key,
    loja_id          uuid          not null references loja (id),
    carga_id         uuid          not null,
    linha            integer       not null,
    tipo             varchar(20)   check (tipo in ('RECEBER_FIADO', 'PAGAR', 'CREDITO_FORNECEDOR')),
    pessoa_documento varchar(20),
    pessoa_nome      varchar(120),
    cliente_id       uuid,
    fornecedor_id    uuid,
    documento_ref    varchar(60),
    vencimento       date,
    valor_original   numeric(14,2),
    -- parcelas já recebidas ou pagas antes da data de corte: histórico, não é movimento de caixa novo
    valor_baixado    numeric(14,2),
    saldo            numeric(14,2),
    -- IMPORTADO: virou título em aberto; REGISTRADO: só histórico (quitado ou crédito, sem título);
    -- EXISTENTE: já importado por carga anterior, idêntico; SEGREGADO: aguarda revisão; ERRO: linha inválida
    situacao         varchar(10)   not null check (situacao in ('IMPORTADO', 'REGISTRADO', 'EXISTENTE', 'SEGREGADO', 'ERRO')),
    codigo           varchar(40),
    mensagem         varchar(500),
    -- identidade da linha (tipo, pessoa, vencimento e referência): impede título duplicado entre cargas
    chave_natural    varchar(64),
    unique (id, loja_id),
    unique (carga_id, linha),
    foreign key (carga_id, loja_id) references abertura_carga (id, loja_id),
    foreign key (cliente_id, loja_id) references cliente (id, loja_id),
    foreign key (fornecedor_id, loja_id) references fornecedor (id, loja_id)
);
create unique index ux_abertura_titulo_natural on abertura_titulo (loja_id, chave_natural)
    where situacao in ('IMPORTADO', 'REGISTRADO');
create index ix_abertura_titulo_carga on abertura_titulo (carga_id, linha);
create index ix_abertura_titulo_segregado on abertura_titulo (loja_id, situacao) where situacao = 'SEGREGADO';

create trigger tg_abertura_carga_imutavel before update or delete on abertura_carga
    for each row execute function registro_imutavel();
create trigger tg_abertura_titulo_imutavel before update or delete on abertura_titulo
    for each row execute function registro_imutavel();

-- retorno-compativel: as restrições abaixo são recriadas na mesma migração com um conjunto maior de valores e as colunas
-- novas são opcionais; a versão anterior só grava títulos de venda (origem, venda e prazo de sempre), que continuam aceitos.

-- Conta a receber de abertura: o fiado antigo não tem venda nem prazo de 15 ou 30 dias.
alter table conta_receber add column abertura_titulo_id uuid;
alter table conta_receber add constraint fk_conta_receber_abertura
    foreign key (abertura_titulo_id, loja_id) references abertura_titulo (id, loja_id);
create unique index ux_conta_receber_abertura on conta_receber (abertura_titulo_id) where abertura_titulo_id is not null;
alter table conta_receber alter column venda_id drop not null;
alter table conta_receber add constraint ck_conta_receber_venda_ou_abertura
    check ((venda_id is null) = (abertura_titulo_id is not null));
alter table conta_receber add constraint ck_conta_receber_abertura_fiado
    check (abertura_titulo_id is null or origem = 'FIADO');
alter table conta_receber drop constraint conta_receber_check3;
alter table conta_receber add constraint ck_conta_receber_prazo_fiado
    check ((origem = 'FIADO' and abertura_titulo_id is null) = (prazo_dias is not null));
-- venda_id já é nulo só na abertura, então a unicidade por venda do fiado segue valendo (índice parcial)

-- Conta a pagar de abertura: nem compra recebida nem despesa do período.
alter table conta_pagar add column abertura_titulo_id uuid;
alter table conta_pagar add constraint fk_conta_pagar_abertura
    foreign key (abertura_titulo_id, loja_id) references abertura_titulo (id, loja_id);
create unique index ux_conta_pagar_abertura on conta_pagar (abertura_titulo_id) where abertura_titulo_id is not null;
alter table conta_pagar drop constraint conta_pagar_origem_check;
alter table conta_pagar add constraint conta_pagar_origem_check check (origem in ('COMPRA', 'DESPESA', 'ABERTURA'));
alter table conta_pagar add constraint ck_conta_pagar_abertura
    check ((origem = 'ABERTURA') = (abertura_titulo_id is not null));
