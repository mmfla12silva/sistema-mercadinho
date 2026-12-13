package br.com.mercadinho.api.catalogo;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Etiqueta de balança (EAN-13 com valor embutido). Cada equipamento homologado da loja tem um perfil com o layout
 * (prefixo, código do produto, valor e dígito verificador). A API interpreta a leitura, acha o produto pesável pelo
 * código de balança e calcula quantidade e total; o PDV vende com o preço vigente do catálogo.
 *
 * <p><b>Arredondamento:</b> a quantidade tem 3 casas (HALF_UP) e o total da linha é {@code quantidade x preço},
 * com 2 casas (HALF_UP), a mesma regra da venda. Quando a etiqueta traz o total (e não o peso), a quantidade é
 * {@code total / preço} com 3 casas e a diferença para o total impresso é informada em {@code diferencaCentavos}.
 */
@Service
public class BalancaService {

    public enum TipoValor { PESO, TOTAL }

    public record Perfil(UUID id, String nome, String equipamento, String prefixo, int tamanhoCodigo, int tamanhoValor,
                         TipoValor tipoValor, String unidadePeso, int casasValor, boolean digitoEan, boolean ativo) {
    }

    /** Resultado da leitura de uma etiqueta. `totalEtiqueta` e `diferencaCentavos` só existem quando o valor é o total. */
    public record Leitura(UUID perfilId, String equipamento, CatalogoService.Produto produto, BigDecimal quantidade,
                          BigDecimal precoUnitario, BigDecimal total, BigDecimal totalEtiqueta,
                          BigDecimal diferencaCentavos, BigDecimal saldo, boolean saldoSuficiente) {
    }

    private static final int TAMANHO_EAN13 = 13;
    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999.999");

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final CatalogoService catalogo;

    public BalancaService(JdbcClient jdbc, AuditoriaService auditoria, CatalogoService catalogo) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.catalogo = catalogo;
    }

    // ---------- perfis ----------

    @Transactional(readOnly = true)
    public List<Perfil> perfis(UUID lojaId) {
        return jdbc.sql("""
                select id, nome, equipamento, prefixo, tamanho_codigo, tamanho_valor, tipo_valor, unidade_peso,
                       casas_valor, digito_ean, ativo
                from balanca_perfil where loja_id = :l order by lower(nome)
                """).param("l", lojaId).query(Perfil.class).list();
    }

    @Transactional
    public Perfil criarPerfil(SessaoUsuario ator, Perfil p) {
        UUID id = UUID.randomUUID();
        validarPerfil(p);
        try {
            jdbc.sql("""
                    insert into balanca_perfil (id, loja_id, nome, equipamento, prefixo, tamanho_codigo, tamanho_valor,
                                                tipo_valor, unidade_peso, casas_valor, digito_ean, ativo)
                    values (:id, :l, :n, :e, :pre, :tc, :tv, :tipo, :un, :cs, :dv, :a)
                    """).params(parametros(ator.lojaId(), id, p)).update();
        } catch (DuplicateKeyException e) {
            throw duplicado();
        }
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "BALANCA_PERFIL_CRIADO", "BALANCA_PERFIL", id.toString(),
                "nome=" + p.nome().trim() + " prefixo=" + p.prefixo() + " tipo=" + p.tipoValor());
        return perfil(ator.lojaId(), id);
    }

    @Transactional
    public Perfil alterarPerfil(SessaoUsuario ator, UUID id, Perfil p) {
        validarPerfil(p);
        int linhas;
        try {
            linhas = jdbc.sql("""
                    update balanca_perfil set nome = :n, equipamento = :e, prefixo = :pre, tamanho_codigo = :tc,
                           tamanho_valor = :tv, tipo_valor = :tipo, unidade_peso = :un, casas_valor = :cs,
                           digito_ean = :dv, ativo = :a
                    where id = :id and loja_id = :l
                    """).params(parametros(ator.lojaId(), id, p)).update();
        } catch (DuplicateKeyException e) {
            throw duplicado();
        }
        if (linhas == 0) {
            throw naoEncontrado();
        }
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "BALANCA_PERFIL_ALTERADO", "BALANCA_PERFIL", id.toString(),
                "nome=" + p.nome().trim() + " prefixo=" + p.prefixo() + " ativo=" + p.ativo());
        return perfil(ator.lojaId(), id);
    }

    // ---------- leitura ----------

    /**
     * Interpreta o código lido. 404 `ETIQUETA_NAO_RECONHECIDA` quando nenhum perfil ativo casa com o prefixo (o PDV
     * trata como código de barras comum); 400 quando o código casa mas é inválido (tamanho, dígito ou valor zero).
     */
    @Transactional(readOnly = true)
    public Leitura interpretar(UUID lojaId, String leitura) {
        String codigo = leitura == null ? "" : leitura.trim();
        List<Perfil> ativos = perfis(lojaId).stream().filter(Perfil::ativo)
                .sorted(Comparator.comparingInt((Perfil p) -> p.prefixo().length()).reversed()).toList();
        Perfil perfil = codigo.matches("[0-9]{" + TAMANHO_EAN13 + "}")
                ? ativos.stream().filter(p -> codigo.startsWith(p.prefixo())).findFirst().orElse(null) : null;
        if (perfil == null) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "ETIQUETA_NAO_RECONHECIDA",
                    "O código não segue o layout de etiqueta de nenhuma balança cadastrada.");
        }
        if (perfil.digitoEan() && !digitoEanConfere(codigo)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ETIQUETA_DIGITO_INVALIDO",
                    "O dígito verificador da etiqueta não confere; releia ou digite a quantidade.");
        }
        int ini = perfil.prefixo().length();
        String plu = codigo.substring(ini, ini + perfil.tamanhoCodigo()).replaceFirst("^0+", "");
        String bruto = codigo.substring(ini + perfil.tamanhoCodigo(), ini + perfil.tamanhoCodigo() + perfil.tamanhoValor());
        BigDecimal valor = new BigDecimal(bruto).movePointLeft(perfil.casasValor());
        if (plu.isEmpty() || valor.signum() <= 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ETIQUETA_INVALIDA",
                    "A etiqueta não traz produto ou valor válido.");
        }
        UUID produtoId = jdbc.sql("""
                select id from produto where loja_id = :l and pesavel and ativo and codigo_balanca = :c
                """).param("l", lojaId).param("c", plu).query(UUID.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                        "Nenhum produto pesável ativo com o código de balança " + plu + "."));
        CatalogoService.Produto produto = catalogo.obter(lojaId, produtoId);

        BigDecimal quantidade;
        BigDecimal totalEtiqueta = null;
        if (perfil.tipoValor() == TipoValor.PESO) {
            quantidade = paraUnidadeDoProduto(valor, perfil.unidadePeso(), produto.unidade());
        } else {
            totalEtiqueta = valor.setScale(2, RoundingMode.HALF_UP);
            quantidade = valor.divide(produto.preco(), 3, RoundingMode.HALF_UP);
        }
        if (quantidade.signum() <= 0 || quantidade.compareTo(MAX_QUANTIDADE) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ETIQUETA_INVALIDA",
                    "A quantidade da etiqueta está fora do limite aceito.");
        }
        BigDecimal total = quantidade.multiply(produto.preco()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal diferenca = totalEtiqueta == null ? null : totalEtiqueta.subtract(total).movePointRight(2);
        BigDecimal saldo = jdbc.sql("select coalesce((select quantidade from estoque_saldo where produto_id = :p), 0)")
                .param("p", produtoId).query(BigDecimal.class).single();
        return new Leitura(perfil.id(), perfil.equipamento(), produto, quantidade, produto.preco(), total,
                totalEtiqueta, diferenca, saldo, saldo.compareTo(quantidade) >= 0);
    }

    // ---------- apoio ----------

    private Perfil perfil(UUID lojaId, UUID id) {
        return perfis(lojaId).stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow(this::naoEncontrado);
    }

    private static java.util.Map<String, Object> parametros(UUID lojaId, UUID id, Perfil p) {
        var m = new java.util.HashMap<String, Object>();
        m.put("id", id);
        m.put("l", lojaId);
        m.put("n", p.nome().trim());
        m.put("e", p.equipamento().trim());
        m.put("pre", p.prefixo());
        m.put("tc", p.tamanhoCodigo());
        m.put("tv", p.tamanhoValor());
        m.put("tipo", p.tipoValor().name());
        m.put("un", p.tipoValor() == TipoValor.PESO ? p.unidadePeso() : null);
        m.put("cs", p.casasValor());
        m.put("dv", p.digitoEan());
        m.put("a", p.ativo());
        return m;
    }

    private static void validarPerfil(Perfil p) {
        String mensagem = null;
        if (p.nome() == null || p.nome().isBlank() || p.nome().trim().length() > 60
                || p.equipamento() == null || p.equipamento().isBlank() || p.equipamento().trim().length() > 80) {
            mensagem = "Informe o nome do perfil e o equipamento homologado.";
        } else if (p.prefixo() == null || !p.prefixo().matches("[0-9]{1,4}")) {
            mensagem = "O prefixo tem de 1 a 4 dígitos.";
        } else if (p.tamanhoCodigo() < 1 || p.tamanhoCodigo() > 10 || p.tamanhoValor() < 1 || p.tamanhoValor() > 9) {
            mensagem = "Tamanhos fora do limite (código de 1 a 10, valor de 1 a 9 dígitos).";
        } else if (p.prefixo().length() + p.tamanhoCodigo() + p.tamanhoValor() + (p.digitoEan() ? 1 : 0) != TAMANHO_EAN13) {
            mensagem = "Prefixo, código, valor e dígito verificador devem somar 13 posições.";
        } else if (p.casasValor() < 0 || p.casasValor() > 4) {
            mensagem = "As casas decimais do valor vão de 0 a 4.";
        } else if (p.tipoValor() == null) {
            mensagem = "Informe se o valor da etiqueta é PESO ou TOTAL.";
        } else if (p.tipoValor() == TipoValor.PESO && !"KG".equals(p.unidadePeso()) && !"G".equals(p.unidadePeso())) {
            mensagem = "Etiqueta de peso exige a unidade do peso (KG ou G).";
        }
        if (mensagem != null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERFIL_BALANCA_INVALIDO", mensagem);
        }
    }

    /** Peso da etiqueta na unidade do produto, com 3 casas (HALF_UP). */
    private static BigDecimal paraUnidadeDoProduto(BigDecimal valor, String unidadePeso, Unidade unidadeProduto) {
        BigDecimal v = valor;
        if ("KG".equals(unidadePeso) && unidadeProduto == Unidade.G) {
            v = v.movePointRight(3);
        } else if ("G".equals(unidadePeso) && unidadeProduto == Unidade.KG) {
            v = v.movePointLeft(3);
        }
        return v.setScale(3, RoundingMode.HALF_UP);
    }

    /** Dígito verificador EAN-13: pesos 1 e 3 alternados nas 12 primeiras posições. */
    static boolean digitoEanConfere(String codigo) {
        int soma = 0;
        for (int i = 0; i < 12; i++) {
            soma += (codigo.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return (10 - soma % 10) % 10 == codigo.charAt(12) - '0';
    }

    private NegocioException duplicado() {
        return new NegocioException(HttpStatus.CONFLICT, "PERFIL_BALANCA_DUPLICADO",
                "Já existe perfil com este nome ou perfil ativo com este prefixo.");
    }

    private NegocioException naoEncontrado() {
        return new NegocioException(HttpStatus.NOT_FOUND, "PERFIL_BALANCA_NAO_ENCONTRADO", "Perfil de balança não encontrado.");
    }
}
