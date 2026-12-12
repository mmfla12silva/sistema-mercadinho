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

/** Cadastro mínimo de fornecedores da loja, usado para identificar a origem dos recebimentos (COM-01 amplia). */
@Service
public class FornecedorService {

    public record Fornecedor(UUID id, String nome, String documento, boolean ativo) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;

    public FornecedorService(JdbcClient jdbc, AuditoriaService auditoria) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
    }

    @Transactional
    public Fornecedor criar(SessaoUsuario ator, String nome, String documento) {
        String n = nome == null ? "" : nome.trim();
        if (n.isEmpty() || n.length() > 120) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "NOME_INVALIDO", "Informe o nome do fornecedor (até 120 caracteres).");
        }
        String doc = documento == null || documento.isBlank() ? null : documento.trim();
        if (doc != null && doc.length() > 20) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DOCUMENTO_INVALIDO", "Documento com até 20 caracteres.");
        }
        UUID id = UUID.randomUUID();
        int criado = jdbc.sql("""
                insert into fornecedor (id, loja_id, nome, documento) values (:id, :l, :n, :d)
                on conflict (loja_id, lower(nome)) do nothing
                """).param("id", id).param("l", ator.lojaId()).param("n", n).param("d", doc).update();
        if (criado == 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "FORNECEDOR_DUPLICADO", "Já existe um fornecedor com este nome.");
        }
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "FORNECEDOR_CRIADO", "FORNECEDOR", id.toString(), "nome=" + n);
        return new Fornecedor(id, n, doc, true);
    }

    @Transactional(readOnly = true)
    public List<Fornecedor> listar(UUID lojaId, String texto) {
        String termo = texto == null ? "" : texto.trim().toLowerCase();
        String like = "%" + termo.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql("""
                select id, nome, documento, ativo from fornecedor
                where loja_id = :l and (:vazio or lower(nome) like :like) order by lower(nome), id limit 200
                """).param("l", lojaId).param("vazio", termo.isEmpty()).param("like", like)
                .query(Fornecedor.class).list();
    }
}
