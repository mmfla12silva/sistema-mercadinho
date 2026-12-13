-- CLI-01: cadastro de clientes da loja e venda a prazo (fiado) identificada no PDV.
-- O cliente é sempre da loja (unique id+loja). O documento (CPF ou CNPJ, só dígitos) é único por loja e é a chave
-- que identifica o cliente duplicado, inclusive sob requisições simultâneas; nome + telefone iguais também duplicam.

insert into perfil_permissao (perfil_id, permissao)
select id, 'CLIENTE_CADASTRAR' from perfil
where padrao and nome in ('Administrador', 'Gerente', 'Operador de Caixa')
on conflict do nothing;
insert into perfil_permissao (perfil_id, permissao)
select id, 'CLIENTE_GERENCIAR' from perfil
where padrao and nome in ('Administrador', 'Gerente')
on conflict do nothing;

create table cliente (
    id                uuid primary key,
    loja_id           uuid          not null references loja (id),
    nome              varchar(120)  not null check (length(trim(nome)) >= 3),
    -- nome sem acento, em minúsculas e com espaços simples: base da detecção de duplicidade
    nome_normalizado  varchar(120)  not null,
    documento         varchar(14)   not null check (documento ~ '^([0-9]{11}|[0-9]{14})$'),
    telefone          varchar(15)   check (telefone is null or telefone ~ '^[0-9]{10,15}$'),
    email             varchar(160),
    ativo             boolean       not null default true,
    criado_por        uuid          not null references usuario (id),
    criado_em         timestamptz   not null default now(),
    atualizado_por    uuid          references usuario (id),
    atualizado_em     timestamptz,
    unique (id, loja_id),
    unique (loja_id, documento)
);
create unique index ux_cliente_nome_telefone on cliente (loja_id, nome_normalizado, telefone) where telefone is not null;
create index ix_cliente_loja_nome on cliente (loja_id, nome_normalizado);

-- A venda guarda o cliente identificado (nulo na venda avulsa). O fiado continua em conta_receber, ligado à venda.
alter table venda add column cliente_id uuid;
alter table venda add constraint fk_venda_cliente foreign key (cliente_id, loja_id) references cliente (id, loja_id);
create index ix_venda_cliente on venda (loja_id, cliente_id) where cliente_id is not null;
