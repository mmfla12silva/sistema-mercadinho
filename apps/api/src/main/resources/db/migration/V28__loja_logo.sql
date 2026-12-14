-- UX-02: logotipo próprio da loja (PNG ou SVG até 512 KB). Loja sem linha, ou com arquivo nulo, usa a marca padrão.
-- Restaurar a marca padrão grava a linha com tipo e dados nulos, incrementando a versão (controle de edição concorrente).
create table loja_logo (
    loja_id        uuid primary key references loja (id),
    versao         integer     not null check (versao >= 1),
    tipo           varchar(20) check (tipo in ('image/png', 'image/svg+xml')),
    dados          bytea check (octet_length(dados) <= 524288),
    atualizada_em  timestamptz not null default now(),
    atualizada_por uuid        not null references usuario (id),
    check ((tipo is null) = (dados is null))
);
