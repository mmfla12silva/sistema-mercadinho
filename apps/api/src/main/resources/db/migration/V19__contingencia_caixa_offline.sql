-- PDV-04: contingência do caixa offline. O que a loja ainda não decidiu fica DESLIGADO por padrão:
-- sem política gravada, nenhuma venda é aceita como contingência e o PDV bloqueia a venda sem rede.

-- Uma linha por loja (a primeira gravação cria). `versao` sobe a cada gravação, para o cliente saber qual regra
-- valia ao gravar a venda e para controle de edição concorrente.
create table contingencia_politica (
    loja_id           uuid        primary key references loja (id),
    versao            integer     not null check (versao >= 1),
    -- venda avulsa (sem cliente identificado, sem fiado) pode continuar sem rede nos terminais abaixo
    venda_avulsa      boolean     not null,
    -- cartão e Pix só entram em contingência com a referência já confirmada na maquininha ou no PSP
    cartao_pix        boolean     not null,
    atualizada_em     timestamptz not null default now(),
    atualizada_por    uuid        not null references usuario (id)
);

-- Terminais que podem operar em contingência (código do terminal, sem diferenciar maiúsculas, como em turno_caixa).
create table contingencia_terminal (
    loja_id  uuid        not null references loja (id),
    terminal varchar(40) not null check (length(trim(terminal)) >= 1),
    primary key (loja_id, terminal)
);

-- Histórico imutável: qual regra valia em cada versão.
create table contingencia_politica_historico (
    id             uuid        primary key,
    loja_id        uuid        not null references loja (id),
    versao         integer     not null,
    venda_avulsa   boolean     not null,
    cartao_pix     boolean     not null,
    terminais      text        not null,
    alterada_em    timestamptz not null default now(),
    alterada_por   uuid        not null references usuario (id),
    unique (loja_id, versao)
);
create trigger tg_contingencia_politica_historico_imutavel before update or delete on contingencia_politica_historico
    for each row execute function registro_imutavel();

-- Origem da venda. `realizada_em` é o horário em que o operador concluiu a venda sem rede (relógio do terminal,
-- só informativo); `criado_em` segue sendo o do servidor. Vendas antigas são ONLINE.
alter table venda add column origem varchar(12) not null default 'ONLINE' check (origem in ('ONLINE', 'CONTINGENCIA'));
alter table venda add column realizada_em timestamptz;
alter table venda add column politica_contingencia_versao integer;
alter table venda add constraint ck_venda_contingencia
    check ((origem = 'CONTINGENCIA' and realizada_em is not null and politica_contingencia_versao is not null)
        or (origem = 'ONLINE' and realizada_em is null and politica_contingencia_versao is null));
