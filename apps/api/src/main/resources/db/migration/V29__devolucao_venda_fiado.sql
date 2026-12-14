-- PDV-03 (fiado): devolução e cancelamento de venda com parte a prazo.
-- O valor devolvido abate primeiro o saldo em aberto do título de fiado; o que passar do saldo é o excedente, tratado
-- pela política aprovada pela loja (sem política, a devolução com excedente é recusada). O título e a parcela são
-- imutáveis nos valores originais; o abatimento é um lançamento próprio, que referencia a devolução, e a parcela só
-- acumula o total abatido. Saldo da parcela = valor - valor_recebido - valor_abatido.
-- retorno-compativel: só acrescenta coluna com padrão 0 e tabelas novas; a versão anterior ignora o abatimento e não
-- grava devolução de venda com fiado (recusa), então não cria saldo que ela não entenda.

alter table conta_receber_parcela add column valor_abatido numeric(14,2) not null default 0;
alter table conta_receber_parcela add constraint ck_conta_receber_parcela_baixado
    check (valor_abatido >= 0 and valor_recebido + valor_abatido <= valor);

-- Abatimento do saldo de fiado por devolução: uma linha por parcela abatida. Imutável.
create table venda_devolucao_abatimento (
    id           uuid primary key,
    loja_id      uuid          not null references loja (id),
    devolucao_id uuid          not null,
    conta_id     uuid          not null,
    parcela_id   uuid          not null,
    valor        numeric(14,2) not null check (valor > 0),
    criado_em    timestamptz   not null default now(),
    unique (id, loja_id),
    unique (devolucao_id, parcela_id),
    foreign key (devolucao_id, loja_id) references venda_devolucao (id, loja_id),
    foreign key (conta_id, loja_id) references conta_receber (id, loja_id),
    foreign key (parcela_id, loja_id) references conta_receber_parcela (id, loja_id)
);
create index ix_venda_devolucao_abatimento_devolucao on venda_devolucao_abatimento (devolucao_id);
create index ix_venda_devolucao_abatimento_conta on venda_devolucao_abatimento (conta_id);
create trigger tg_venda_devolucao_abatimento_imutavel before update or delete on venda_devolucao_abatimento
    for each row execute function registro_imutavel();

-- Política da loja para o excedente da devolução de fiado parcialmente pago. Sem linha = política ainda não aprovada:
-- a devolução que gerar excedente é recusada, sem nenhum efeito. RESTITUIR devolve o excedente ao cliente pelos
-- meios em que ele efetivamente pagou (venda e recebimentos do título). Crédito em conta do cliente não existe
-- no produto e depende de decisão da loja.
create table loja_politica_devolucao_fiado (
    loja_id        uuid primary key references loja (id),
    excedente      varchar(12) not null check (excedente in ('RESTITUIR')),
    atualizada_em  timestamptz not null default now(),
    atualizada_por uuid        not null references usuario (id)
);
