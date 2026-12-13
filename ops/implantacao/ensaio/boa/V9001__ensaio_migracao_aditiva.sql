-- Ensaio OPS-02: migração compatível com a versão anterior (só acrescenta). Nunca vai para o esquema real.
create table ensaio_implantacao_marcador (
    id        integer primary key,
    descricao text not null
);
insert into ensaio_implantacao_marcador (id, descricao) values (1, 'migração aditiva do ensaio de virada');
