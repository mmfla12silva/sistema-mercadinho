-- UX-02: tema visual por loja (cor primária). Loja sem linha usa o padrão (versão 0, verde petróleo #0F766E).
-- A cor só muda botões, links e itens selecionados; estados semânticos (erro, sucesso, alerta) não dependem dela.
create table loja_tema (
    loja_id        uuid primary key references loja (id),
    -- cada gravação incrementa a versão; o cliente envia a versão que viu (controle de edição concorrente)
    versao         integer     not null check (versao >= 1),
    cor_primaria   char(7)     not null check (cor_primaria ~ '^#[0-9A-F]{6}$'),
    atualizada_em  timestamptz not null default now(),
    atualizada_por uuid        not null references usuario (id)
);
