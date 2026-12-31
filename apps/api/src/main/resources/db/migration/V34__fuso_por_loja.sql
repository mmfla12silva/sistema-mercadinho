-- MERC-REV-017: fuso de cada loja, que define onde começa e termina cada dia de vendas, vencimentos e validade.
-- A coluna tem padrão, então a versão anterior da API continua funcionando depois de um retorno.
alter table loja add column fuso varchar(64) not null default 'America/Cuiaba';
