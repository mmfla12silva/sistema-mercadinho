-- SEC-01: privacidade operacional. Solicitações de titulares de dados (acesso, correção e anonimização), anonimização
-- do cadastro de cliente e permissão própria para atendê-las e executar o descarte por retenção.
-- retorno-compativel: o DROP troca a restrição de formato do documento por outra mais permissiva (aceita nulo, que só existe depois de uma anonimização, e mantém o mesmo formato para valores preenchidos); a versão anterior continua gravando documentos válidos e lê documento nulo como "***". O DROP NOT NULL e as colunas novas (sem NOT NULL) não afetam a versão anterior, e as tabelas novas ficam sem uso por ela.

-- Anonimização: o cadastro perde nome, documento, telefone e e-mail e fica inativo; vendas e títulos continuam ligados
-- ao registro (cliente_id), que apenas não identifica mais ninguém. Venda, valores e fiscal seguem pelo prazo legal.
alter table cliente alter column documento drop not null;
alter table cliente drop constraint cliente_documento_check;
alter table cliente add constraint cliente_documento_check
    check (documento is null or documento ~ '^([0-9]{11}|[0-9]{14})$');
alter table cliente add column anonimizado_em timestamptz;
alter table cliente add column anonimizado_por uuid references usuario (id);
alter table cliente add constraint cliente_anonimizado_sem_dados check (
    anonimizado_em is null or (documento is null and telefone is null and email is null and not ativo));

create table solicitacao_titular (
    id            uuid primary key,
    loja_id       uuid          not null references loja (id),
    cliente_id    uuid          not null,
    tipo          varchar(14)   not null check (tipo in ('ACESSO', 'CORRECAO', 'ANONIMIZACAO')),
    -- descrição curta do pedido; não repita documento, telefone ou e-mail aqui
    descricao     varchar(300),
    status        varchar(10)   not null default 'ABERTA' check (status in ('ABERTA', 'ATENDIDA', 'NEGADA')),
    prazo_ate     date          not null,
    aberta_por    uuid          not null references usuario (id),
    aberta_em     timestamptz   not null default now(),
    resolvida_por uuid          references usuario (id),
    resolvida_em  timestamptz,
    resolucao     varchar(300),
    unique (id, loja_id),
    foreign key (cliente_id, loja_id) references cliente (id, loja_id),
    check ((status = 'ABERTA') = (resolvida_em is null)),
    check (status = 'ABERTA' or (resolvida_por is not null and resolucao is not null))
);
create index ix_solicitacao_titular_loja on solicitacao_titular (loja_id, status, prazo_ate);

-- PRIVACIDADE_GERENCIAR atende solicitações, exporta os dados do titular, anonimiza e executa o descarte por retenção.
-- Perfis padrão existentes recebem aqui (só o Administrador); lojas novas, por PerfisPadrao.
insert into perfil_permissao (perfil_id, permissao)
select id, 'PRIVACIDADE_GERENCIAR' from perfil
where padrao and nome = 'Administrador'
on conflict do nothing;

-- Descarte por retenção percorre sessões vencidas por loja.
create index ix_sessao_expira on sessao (expira_em);
