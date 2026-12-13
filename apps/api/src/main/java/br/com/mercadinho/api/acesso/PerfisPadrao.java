package br.com.mercadinho.api.acesso;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Perfis iniciais de cada loja: Administrador, Gerente, Operador de Caixa e Estoquista. */
@Component
public class PerfisPadrao {

    public static final String ADMINISTRADOR = "Administrador";
    public static final String GERENTE = "Gerente";
    public static final String OPERADOR_CAIXA = "Operador de Caixa";
    public static final String ESTOQUISTA = "Estoquista";

    static final Map<String, Set<Permissao>> DEFINICAO = new LinkedHashMap<>();

    static {
        DEFINICAO.put(ADMINISTRADOR, EnumSet.allOf(Permissao.class));
        Set<Permissao> gerente = EnumSet.allOf(Permissao.class);
        gerente.remove(Permissao.USUARIO_GERENCIAR);
        gerente.remove(Permissao.PERFIL_GERENCIAR);
        gerente.remove(Permissao.ALCADA_SUPERIOR);
        gerente.remove(Permissao.FECHAMENTO_REABRIR);
        gerente.remove(Permissao.PRIVACIDADE_GERENCIAR);
        DEFINICAO.put(GERENTE, gerente);
        DEFINICAO.put(OPERADOR_CAIXA, EnumSet.of(Permissao.PDV_OPERAR, Permissao.CAIXA_OPERAR,
                Permissao.RECEBIVEL_RECEBER, Permissao.CLIENTE_CADASTRAR));
        DEFINICAO.put(ESTOQUISTA, EnumSet.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.CONTAGEM_REGISTRAR,
                Permissao.COMPRA_GERENCIAR));
    }

    private final JdbcClient jdbc;

    public PerfisPadrao(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Cria os perfis padrão que ainda não existem na loja (idempotente). */
    @Transactional
    public void garantir(UUID lojaId) {
        DEFINICAO.forEach((nome, permissoes) -> {
            int criado = jdbc.sql("""
                    insert into perfil (id, loja_id, nome, padrao, protegido)
                    values (:id, :loja, :nome, true, :protegido)
                    on conflict do nothing
                    """)
                    .param("id", UUID.randomUUID())
                    .param("loja", lojaId)
                    .param("nome", nome)
                    .param("protegido", ADMINISTRADOR.equals(nome))
                    .update();
            if (criado == 1) {
                UUID perfilId = jdbc.sql("select id from perfil where loja_id = :loja and lower(nome) = lower(:nome)")
                        .param("loja", lojaId).param("nome", nome).query(UUID.class).single();
                permissoes.forEach(p -> jdbc.sql("insert into perfil_permissao (perfil_id, permissao) values (:p, :perm)")
                        .param("p", perfilId).param("perm", p.name()).update());
            }
        });
    }
}
