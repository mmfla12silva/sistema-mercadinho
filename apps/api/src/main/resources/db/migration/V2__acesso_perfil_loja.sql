-- AUTH-01: usuários, perfis por loja, vínculo usuário-loja, sessões e auditoria.

create table usuario (
    id                uuid primary key,
    nome              varchar(120) not null,
    email             varchar(254) not null,
    senha_hash        varchar(100) not null,
    ativo             boolean      not null default true,
    tentativas_falhas integer      not null default 0,
    bloqueado_ate     timestamptz,
    criado_em         timestamptz  not null default now()
);
create unique index ux_usuario_email on usuario (lower(email));

create table perfil (
    id        uuid primary key,
    loja_id   uuid         not null references loja (id),
    nome      varchar(60)  not null,
    padrao    boolean      not null default false,
    protegido boolean      not null default false,
    criado_em timestamptz  not null default now(),
    unique (id, loja_id)
);
create unique index ux_perfil_loja_nome on perfil (loja_id, lower(nome));

create table perfil_permissao (
    perfil_id uuid        not null references perfil (id) on delete cascade,
    permissao varchar(60) not null,
    primary key (perfil_id, permissao)
);

-- A chave composta impede, no banco, vincular um usuário a perfil de outra loja.
create table vinculo_loja (
    id          uuid primary key,
    usuario_id  uuid        not null references usuario (id),
    loja_id     uuid        not null references loja (id),
    perfil_id   uuid        not null,
    ativo       boolean     not null default true,
    criado_em   timestamptz not null default now(),
    revogado_em timestamptz,
    unique (usuario_id, loja_id),
    foreign key (perfil_id, loja_id) references perfil (id, loja_id)
);

-- Sessão opaca e revogável; só o hash SHA-256 do token é guardado.
create table sessao (
    id          uuid primary key,
    token_hash  varchar(64) not null unique,
    usuario_id  uuid        not null references usuario (id),
    loja_id     uuid        not null references loja (id),
    criada_em   timestamptz not null default now(),
    expira_em   timestamptz not null,
    revogada_em timestamptz
);
create index ix_sessao_usuario_loja on sessao (usuario_id, loja_id) where revogada_em is null;

create table auditoria (
    id          uuid primary key,
    loja_id     uuid references loja (id),
    operador_id uuid references usuario (id),
    acao        varchar(60)  not null,
    alvo_tipo   varchar(40),
    alvo_id     varchar(64),
    detalhe     varchar(500),
    criada_em   timestamptz  not null default now()
);
create index ix_auditoria_loja_data on auditoria (loja_id, criada_em desc);

create function auditoria_imutavel() returns trigger as $$
begin
    raise exception 'A trilha de auditoria não pode ser alterada ou apagada';
end;
$$ language plpgsql;

create trigger tg_auditoria_imutavel
    before update or delete on auditoria
    for each row execute function auditoria_imutavel();
