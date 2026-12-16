-- #125: o documento de compra sem pedido gera obrigação de origem COMPRA (antes, DESPESA).
-- retorno-compativel: a regra nova só afrouxa a anterior (COMPRA passa a aceitar pedido nulo); toda linha válida na versão
-- anterior continua válida, e a versão anterior lê COMPRA sem pedido (pedido_compra_id é opcional na leitura).
-- A tabela é imutável por gatilho de auditoria: nenhuma obrigação já gravada é reescrita.
do $$
declare c text;
begin
    for c in select conname from pg_constraint
             where conrelid = 'conta_pagar'::regclass and contype = 'c'
               and pg_get_constraintdef(oid) ilike '%pedido_compra_id is not null%' loop
        execute format('alter table conta_pagar drop constraint %I', c);
    end loop;
end $$;

-- Pedido só existe em compra; compra pode vir de documento sem pedido.
alter table conta_pagar add constraint conta_pagar_pedido_so_em_compra check (pedido_compra_id is null or origem = 'COMPRA');
