-- CAT-02: produtos pesáveis, etiqueta de balança por equipamento homologado e conversão de embalagens.
-- O estoque continua numa única unidade por produto (a unidade de venda). A embalagem só converte na entrada.

-- Produto pesável: vendido por peso (KG ou G) e identificado na etiqueta da balança pelo código de balança (PLU).
-- O PLU é guardado sem zeros à esquerda, para casar com qualquer largura de campo do equipamento.
alter table produto add column pesavel boolean not null default false;
alter table produto add column codigo_balanca varchar(10);
alter table produto add constraint ck_produto_pesavel check (
    (not pesavel and codigo_balanca is null)
    or (pesavel and unidade in ('KG', 'G') and codigo_balanca ~ '^[1-9][0-9]{0,9}$'));
create unique index ux_produto_loja_codigo_balanca on produto (loja_id, codigo_balanca) where codigo_balanca is not null;

-- Embalagens do produto: quanto da unidade de venda cabe em cada caixa ou pacote. O fator vale para os próximos
-- recebimentos; cada recebimento guarda o fator usado (recebimento_item_embalagem), então mudar o fator não
-- reescreve o histórico.
create table produto_embalagem (
    id         uuid primary key,
    loja_id    uuid          not null references loja (id),
    produto_id uuid          not null,
    nome       varchar(40)   not null,
    tipo       varchar(3)    not null check (tipo in ('CX', 'PCT')),
    fator      numeric(14,3) not null check (fator > 0),
    ativo      boolean       not null default true,
    criado_em  timestamptz   not null default now(),
    unique (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create unique index ux_produto_embalagem_nome on produto_embalagem (produto_id, lower(nome));

-- Conversão aplicada a um item recebido por embalagem: quantidade de embalagens, fator e quantidade resultante
-- na unidade de venda (a que entrou no saldo). O custo informado por embalagem fica no item já dividido pelo fator.
create table recebimento_item_embalagem (
    recebimento_item_id    uuid primary key,
    loja_id                uuid          not null references loja (id),
    embalagem_id           uuid          not null,
    embalagem_nome         varchar(40)   not null,
    tipo                   varchar(3)    not null,
    quantidade_embalagens  numeric(14,3) not null check (quantidade_embalagens > 0),
    fator                  numeric(14,3) not null check (fator > 0),
    custo_embalagem        numeric(14,4) not null check (custo_embalagem >= 0),
    foreign key (recebimento_item_id, loja_id) references recebimento_item (id, loja_id),
    foreign key (embalagem_id, loja_id) references produto_embalagem (id, loja_id)
);
create trigger tg_recebimento_item_embalagem_imutavel before update or delete on recebimento_item_embalagem
    for each row execute function registro_imutavel();

-- Perfil de etiqueta de balança (EAN-13 com valor embutido), um por equipamento homologado na loja.
-- Layout: prefixo + código do produto + valor + dígito verificador EAN-13 (opcional).
create table balanca_perfil (
    id             uuid primary key,
    loja_id        uuid         not null references loja (id),
    nome           varchar(60)  not null,
    equipamento    varchar(80)  not null,
    prefixo        varchar(4)   not null check (prefixo ~ '^[0-9]{1,4}$'),
    tamanho_codigo smallint     not null check (tamanho_codigo between 1 and 10),
    tamanho_valor  smallint     not null check (tamanho_valor between 1 and 9),
    tipo_valor     varchar(5)   not null check (tipo_valor in ('PESO', 'TOTAL')),
    unidade_peso   varchar(2)   check (unidade_peso in ('KG', 'G')),
    casas_valor    smallint     not null check (casas_valor between 0 and 4),
    digito_ean     boolean      not null default true,
    ativo          boolean      not null default true,
    criado_em      timestamptz  not null default now(),
    unique (id, loja_id),
    -- o código inteiro tem 13 posições
    check (length(prefixo) + tamanho_codigo + tamanho_valor + (case when digito_ean then 1 else 0 end) = 13),
    check ((tipo_valor = 'PESO') = (unidade_peso is not null))
);
create unique index ux_balanca_perfil_nome on balanca_perfil (loja_id, lower(nome));
create unique index ux_balanca_perfil_prefixo on balanca_perfil (loja_id, prefixo) where ativo;
