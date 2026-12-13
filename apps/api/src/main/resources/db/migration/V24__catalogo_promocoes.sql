-- CAT-03: promoções por loja, vigência, produtos e quantidade, com prioridade e acúmulo de regras. A venda
-- copia no item o desconto promocional e a regra aplicada (nome, tipo, valor, prioridade), então a venda e a
-- devolução mantêm o preço aplicado e sua origem mesmo que a promoção seja encerrada depois. Tudo é por loja.
-- retorno-compativel: o único DROP troca a restrição de aprovador em venda por outra mais permissiva (aceita desconto_total = desconto_promocional sem aprovador); a versão anterior não grava desconto promocional (coluna com default 0) e sempre informa o aprovador quando há desconto, então continua aceita. As demais estruturas são novas, e as colunas adicionadas têm default.

create table promocao (
    id                uuid primary key,
    loja_id           uuid          not null references loja (id),
    nome              varchar(80)   not null check (length(trim(nome)) >= 3),
    -- PERCENTUAL: valor = % sobre o valor da linha. PRECO_FIXO: valor = preço unitário promocional.
    tipo              varchar(12)   not null check (tipo in ('PERCENTUAL', 'PRECO_FIXO')),
    valor             numeric(14,2) not null check (valor > 0),
    -- a regra só vale a partir desta quantidade na mesma linha da venda ("leve 3 pague menos")
    quantidade_minima numeric(14,3) not null default 1 check (quantidade_minima > 0),
    -- menor número = maior prioridade. Em empate vence o maior desconto, depois a regra mais antiga.
    prioridade        integer       not null check (prioridade between 1 and 999),
    -- só soma com outras regras também acumuláveis; a de maior prioridade sempre entra
    acumulavel        boolean       not null default false,
    -- vigência: inicio inclusive, fim exclusive
    inicio            timestamptz   not null,
    fim               timestamptz   not null,
    -- encerramento antecipado (ou cancelamento antes do início): vale para instantes anteriores a ele
    encerrada_em      timestamptz,
    encerrada_por     uuid          references usuario (id),
    motivo_encerramento varchar(200),
    criada_por        uuid          not null references usuario (id),
    criada_em         timestamptz   not null default now(),
    atualizada_em     timestamptz   not null default now(),
    unique (id, loja_id),
    check (fim > inicio),
    check (tipo <> 'PERCENTUAL' or valor < 100),
    check ((encerrada_em is null) = (encerrada_por is null))
);
create index ix_promocao_loja_vigencia on promocao (loja_id, inicio, fim);

create table promocao_produto (
    promocao_id uuid not null,
    loja_id     uuid not null references loja (id),
    produto_id  uuid not null,
    primary key (promocao_id, produto_id),
    foreign key (promocao_id, loja_id) references promocao (id, loja_id),
    foreign key (produto_id, loja_id) references produto (id, loja_id)
);
create index ix_promocao_produto_produto on promocao_produto (produto_id);

-- Item da venda: `desconto` continua sendo o desconto total da linha (promocional + manual autorizado);
-- `desconto_promocional` é a parte vinda de promoções. O preço de tabela segue em `preco_unitario`.
alter table venda_item add column desconto_promocional numeric(14,2) not null default 0
    check (desconto_promocional >= 0);
alter table venda_item add constraint ck_venda_item_desconto_promocional check (desconto_promocional <= desconto);

alter table venda add column desconto_promocional numeric(14,2) not null default 0
    check (desconto_promocional >= 0);
alter table venda add constraint ck_venda_desconto_promocional check (desconto_promocional <= desconto_total);

-- Só o desconto manual exige quem o aprovou; o promocional foi autorizado ao criar a promoção.
do $$
declare nome_ck text;
begin
    select conname into nome_ck from pg_constraint
    where conrelid = 'venda'::regclass and contype = 'c'
      and pg_get_constraintdef(oid) ilike '%desconto_aprovador_id IS NOT NULL%';
    if nome_ck is not null then
        execute format('alter table venda drop constraint %I', nome_ck);
    end if;
end $$;
alter table venda add constraint ck_venda_desconto_aprovador
    check (desconto_total = desconto_promocional or desconto_aprovador_id is not null);

-- Regra aplicada em cada linha, na ordem de aplicação. Copia os parâmetros da regra na hora da venda.
create table venda_item_promocao (
    id                uuid primary key,
    loja_id           uuid          not null references loja (id),
    venda_item_id     uuid          not null,
    promocao_id       uuid          not null,
    ordem             integer       not null check (ordem >= 1),
    nome              varchar(80)   not null,
    tipo              varchar(12)   not null check (tipo in ('PERCENTUAL', 'PRECO_FIXO')),
    valor_regra       numeric(14,2) not null,
    quantidade_minima numeric(14,3) not null,
    prioridade        integer       not null,
    acumulavel        boolean       not null,
    desconto          numeric(14,2) not null check (desconto > 0),
    unique (venda_item_id, ordem),
    foreign key (venda_item_id, loja_id) references venda_item (id, loja_id),
    foreign key (promocao_id, loja_id) references promocao (id, loja_id)
);
create index ix_venda_item_promocao_promocao on venda_item_promocao (promocao_id);

create trigger tg_venda_item_promocao_imutavel before update or delete on venda_item_promocao
    for each row execute function registro_imutavel();
