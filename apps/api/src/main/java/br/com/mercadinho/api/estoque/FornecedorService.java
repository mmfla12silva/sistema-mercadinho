package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cadastro de fornecedores da loja: origem dos recebimentos e destino dos pedidos de compra (COM-01). */
@Service
public class FornecedorService {

    public record Fornecedor(UUID id, String nome, String documento, boolean ativo, String contato, String telefone,
                             String email, String observacao) {
    }

    /** Dados editáveis. Campos opcionais vazios viram nulos. */
    public record Dados(String nome, String documento, String contato, String telefone, String email,
                        String observacao) {
    }

    private static final String COLUNAS = "id, nome, documento, ativo, contato, telefone, email, observacao";

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;

    public FornecedorService(JdbcClient jdbc, AuditoriaService auditoria) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
    }

    @Transactional
    public Fornecedor criar(SessaoUsuario ator, String nome, String documento) {
        return criar(ator, new Dados(nome, documento, null, null, null, null));
    }

    @Transactional
    public Fornecedor criar(SessaoUsuario ator, Dados dados) {
        Dados d = validar(dados);
        UUID id = UUID.randomUUID();
        int criado = jdbc.sql("""
                insert into fornecedor (id, loja_id, nome, documento, contato, telefone, email, observacao)
                values (:id, :l, :n, :d, :c, :t, :e, :o)
                on conflict (loja_id, lower(nome)) do nothing
                """).param("id", id).param("l", ator.lojaId()).param("n", d.nome()).param("d", d.documento())
                .param("c", d.contato()).param("t", d.telefone()).param("e", d.email()).param("o", d.observacao())
                .update();
        if (criado == 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "FORNECEDOR_DUPLICADO", "Já existe um fornecedor com este nome.");
        }
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "FORNECEDOR_CRIADO", "FORNECEDOR", id.toString(), "nome=" + d.nome());
        return obter(ator.lojaId(), id);
    }

    /** Altera os dados e a situação (ativo). Fornecedor inativo não recebe novos pedidos; o histórico permanece. */
    @Transactional
    public Fornecedor atualizar(SessaoUsuario ator, UUID id, Dados dados, boolean ativo) {
        Dados d = validar(dados);
        int alterado;
        try {
            alterado = jdbc.sql("""
                    update fornecedor set nome = :n, documento = :d, contato = :c, telefone = :t, email = :e,
                                          observacao = :o, ativo = :a, atualizado_em = now()
                    where id = :id and loja_id = :l
                    """).param("n", d.nome()).param("d", d.documento()).param("c", d.contato()).param("t", d.telefone())
                    .param("e", d.email()).param("o", d.observacao()).param("a", ativo).param("id", id)
                    .param("l", ator.lojaId()).update();
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new NegocioException(HttpStatus.CONFLICT, "FORNECEDOR_DUPLICADO", "Já existe um fornecedor com este nome.");
        }
        if (alterado == 0) {
            throw naoEncontrado();
        }
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "FORNECEDOR_ALTERADO", "FORNECEDOR", id.toString(),
                "nome=" + d.nome() + " ativo=" + ativo);
        return obter(ator.lojaId(), id);
    }

    @Transactional(readOnly = true)
    public Fornecedor obter(UUID lojaId, UUID id) {
        return jdbc.sql("select " + COLUNAS + " from fornecedor where id = :id and loja_id = :l")
                .param("id", id).param("l", lojaId).query(Fornecedor.class).optional().orElseThrow(FornecedorService::naoEncontrado);
    }

    @Transactional(readOnly = true)
    public List<Fornecedor> listar(UUID lojaId, String texto) {
        String termo = texto == null ? "" : texto.trim().toLowerCase();
        String like = "%" + termo.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql("select " + COLUNAS + """
                 from fornecedor
                where loja_id = :l and (:vazio or lower(nome) like :like or lower(coalesce(documento, '')) like :like)
                order by lower(nome), id limit 200
                """).param("l", lojaId).param("vazio", termo.isEmpty()).param("like", like)
                .query(Fornecedor.class).list();
    }

    private static NegocioException naoEncontrado() {
        return new NegocioException(HttpStatus.NOT_FOUND, "FORNECEDOR_NAO_ENCONTRADO", "Fornecedor não encontrado.");
    }

    private static Dados validar(Dados d) {
        String n = d.nome() == null ? "" : d.nome().trim();
        if (n.isEmpty() || n.length() > 120) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "NOME_INVALIDO", "Informe o nome do fornecedor (até 120 caracteres).");
        }
        String email = EstoqueService.vazioParaNulo(d.email(), 120, "EMAIL_INVALIDO");
        if (email != null && !email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "EMAIL_INVALIDO", "E-mail do fornecedor inválido.");
        }
        return new Dados(n, EstoqueService.vazioParaNulo(d.documento(), 20, "DOCUMENTO_INVALIDO"),
                EstoqueService.vazioParaNulo(d.contato(), 120, "CONTATO_INVALIDO"),
                EstoqueService.vazioParaNulo(d.telefone(), 30, "TELEFONE_INVALIDO"), email,
                EstoqueService.vazioParaNulo(d.observacao(), 200, "OBSERVACAO_INVALIDA"));
    }
}
