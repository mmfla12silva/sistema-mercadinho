-- Ensaio OPS-02: migração que falha de propósito para acionar o retorno automático. Nunca vai para o esquema real.
create table ensaio_implantacao_parcial (id integer primary key);
select 1 / 0;
