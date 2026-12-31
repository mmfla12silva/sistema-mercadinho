package br.com.mercadinho.api.cliente;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.cliente.ClienteService.AlteracaoDados;
import br.com.mercadinho.api.cliente.ClienteService.Cliente;
import br.com.mercadinho.api.cliente.ClienteService.Dados;
import br.com.mercadinho.api.cliente.ClienteService.Historico;
import br.com.mercadinho.api.financeiro.ContaReceberService.SituacaoFiado;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Clientes da loja (CLI-01). Cadastrar e consultar: CLIENTE_CADASTRAR ou CLIENTE_GERENCIAR (a consulta também vale
 * para quem opera o PDV). Documento completo, contato, histórico, alteração do documento e inativação: só
 * CLIENTE_GERENCIAR (o histórico também aceita FINANCEIRO_CONSULTAR).
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/clientes")
@Tag(name = "Clientes")
public class ClienteController {

    public record CadastroRequisicao(
            @NotBlank @Size(min = 3, max = 120) String nome,
            @NotBlank @Size(max = 20) String documento,
            @Size(max = 20) String telefone,
            @Size(max = 160) String email) {
    }

    public record AlteracaoRequisicao(
            @Size(min = 3, max = 120) String nome,
            @Size(max = 20) String documento,
            @Size(max = 20) String telefone,
            @Size(max = 160) String email,
            Boolean ativo) {
    }

    private static final Set<Permissao> CONSULTA = Set.of(Permissao.CLIENTE_CADASTRAR, Permissao.CLIENTE_GERENCIAR,
            Permissao.PDV_OPERAR);
    private static final Set<Permissao> CADASTRO = Set.of(Permissao.CLIENTE_CADASTRAR, Permissao.CLIENTE_GERENCIAR);
    private static final Set<Permissao> HISTORICO = Set.of(Permissao.CLIENTE_GERENCIAR, Permissao.FINANCEIRO_CONSULTAR);

    private final Acesso acesso;
    private final ClienteService clientes;

    public ClienteController(Acesso acesso, ClienteService clientes) {
        this.acesso = acesso;
        this.clientes = clientes;
    }

    @PostMapping
    @Operation(summary = "Cadastra o cliente da loja (nome e CPF ou CNPJ válido; telefone e e-mail opcionais). "
            + "409 CLIENTE_DUPLICADO quando o documento, ou o mesmo nome com o mesmo telefone, já existe (informa o cadastro). "
            + "400: NOME_INVALIDO, DOCUMENTO_INVALIDO, TELEFONE_INVALIDO, EMAIL_INVALIDO")
    public ResponseEntity<Cliente> cadastrar(@PathVariable UUID lojaId, @Valid @RequestBody CadastroRequisicao r) {
        var sessao = acesso.exigirAlguma(lojaId, CADASTRO);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(clientes.cadastrar(sessao, new Dados(r.nome(), r.documento(), r.telefone(), r.email())));
    }

    @GetMapping
    @Operation(summary = "Busca parcial por nome, documento ou telefone (só ativos, salvo incluirInativos). Quem não tem "
            + "CLIENTE_GERENCIAR vê o documento mascarado e não vê contato")
    public List<Cliente> buscar(@PathVariable UUID lojaId, @RequestParam(required = false) String q,
                                @RequestParam(defaultValue = "false") boolean incluirInativos,
                                @RequestParam(defaultValue = "30") int limite,
                                @RequestParam(defaultValue = "0") int deslocamento) {
        var sessao = acesso.exigirAlguma(lojaId, CONSULTA);
        boolean inativos = incluirInativos && sessao.permissoes().contains(Permissao.CLIENTE_GERENCIAR);
        return clientes.buscar(sessao, q, inativos, limite, deslocamento);
    }

    @GetMapping("/documento/{documento}")
    @Operation(summary = "Consulta exata pelo CPF ou CNPJ (com ou sem pontuação); 404 se não houver cadastro")
    public Cliente porDocumento(@PathVariable UUID lojaId, @PathVariable String documento) {
        return clientes.porDocumento(acesso.exigirAlguma(lojaId, CONSULTA), documento);
    }

    @GetMapping("/{clienteId}")
    @Operation(summary = "Consulta o cliente da loja")
    public Cliente obter(@PathVariable UUID lojaId, @PathVariable UUID clienteId) {
        return clientes.obter(acesso.exigirAlguma(lojaId, CONSULTA), clienteId);
    }

    @PutMapping("/{clienteId}")
    @Operation(summary = "Altera nome, contato e situação (campos ausentes ficam como estão). Trocar o documento ou "
            + "inativar exige CLIENTE_GERENCIAR; inativar com fiado em aberto responde 409 CLIENTE_COM_FIADO_ABERTO. "
            + "Toda alteração é auditada")
    public Cliente alterar(@PathVariable UUID lojaId, @PathVariable UUID clienteId,
                           @Valid @RequestBody AlteracaoRequisicao r) {
        var sessao = acesso.exigirAlguma(lojaId, CADASTRO);
        return clientes.alterar(sessao, clienteId,
                new AlteracaoDados(r.nome(), r.documento(), r.telefone(), r.email(), r.ativo()));
    }

    @GetMapping("/{clienteId}/fiado")
    @Operation(summary = "Saldo de fiado em aberto e bloqueio do cliente (bloqueado=true impede nova venda ao cliente "
            + "identificado até a quitação integral). Serve ao PDV para avisar antes de fechar a venda")
    public SituacaoFiado fiado(@PathVariable UUID lojaId, @PathVariable UUID clienteId) {
        acesso.exigirAlguma(lojaId, CONSULTA);
        return clientes.situacaoFiado(lojaId, clienteId);
    }

    @GetMapping("/{clienteId}/historico")
    @Operation(summary = "Histórico autorizado: vendas identificadas e títulos de fiado do cliente, com a situação do fiado. "
            + "Exige CLIENTE_GERENCIAR ou FINANCEIRO_CONSULTAR; a consulta é auditada")
    public Historico historico(@PathVariable UUID lojaId, @PathVariable UUID clienteId) {
        return clientes.historico(acesso.exigirAlguma(lojaId, HISTORICO), clienteId);
    }
}
