-- Base do piloto: dados operacionais são vinculados à loja.
create table loja (
    id         uuid primary key,
    nome       varchar(120) not null,
    ativa      boolean      not null default true,
    criada_em  timestamptz  not null default now()
);

comment on table loja is 'Loja do piloto; dados operacionais referenciam esta tabela.';
