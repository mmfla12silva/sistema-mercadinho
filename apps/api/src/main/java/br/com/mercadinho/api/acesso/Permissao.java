package br.com.mercadinho.api.acesso;

/** Permissões por ação. Cada operação protegida da API exige uma delas na loja da sessão. */
public enum Permissao {
    USUARIO_GERENCIAR("Criar usuários, vinculá-los à loja, alterar perfil e revogar acesso"),
    PERFIL_GERENCIAR("Criar e configurar perfis da loja"),
    AUDITORIA_CONSULTAR("Consultar a trilha de auditoria da loja"),
    AJUSTE_APROVAR("Aprovar ajustes de estoque"),
    DESCONTO_APROVAR("Aprovar descontos"),
    ESTORNO_APROVAR("Aprovar estornos"),
    CATALOGO_GERENCIAR("Gerenciar produtos, códigos e preços"),
    ESTOQUE_MOVIMENTAR("Registrar recebimentos e movimentos de estoque"),
    CONTAGEM_REGISTRAR("Registrar contagens de estoque"),
    PDV_OPERAR("Operar o PDV e registrar vendas"),
    CAIXA_OPERAR("Abrir, movimentar e fechar o caixa"),
    CAIXA_AUTORIZAR("Autorizar sangrias acima do limite do caixa"),
    RELATORIO_CONSULTAR("Consultar relatórios da loja"),
    LOJA_CONFIGURAR("Configurar loja, terminais, meios de pagamento e alçadas"),
    ALCADA_SUPERIOR("Aprovar estornos e ajustes acima da alçada configurada da loja"),
    COMPRA_GERENCIAR("Gerenciar fornecedores e pedidos de compra"),
    COMPRA_APROVAR("Aprovar pedidos de compra"),
    CONCILIACAO_GERENCIAR("Importar extratos de cartão e Pix, reprocessar e resolver divergências de conciliação"),
    FINANCEIRO_GERENCIAR("Gerar contas a pagar e registrar pagamentos"),
    FINANCEIRO_CONSULTAR("Consultar contas a pagar e o fluxo de caixa"),
    RECEBIVEL_RECEBER("Registrar recebimentos (baixas) de contas a receber, inclusive fiado"),
    CLIENTE_CADASTRAR("Cadastrar e consultar clientes da loja"),
    CLIENTE_GERENCIAR("Alterar e inativar clientes e consultar o histórico e o saldo de fiado"),
    FECHAMENTO_FINANCEIRO("Fechar períodos financeiros, definir o critério de custo e lançar ajustes auditados"),
    FECHAMENTO_REABRIR("Reabrir um período financeiro fechado"),
    PRIVACIDADE_GERENCIAR("Atender solicitações de titulares, exportar os dados de um titular, anonimizar cadastros e executar o descarte por retenção");

    private final String descricao;

    Permissao(String descricao) {
        this.descricao = descricao;
    }

    public String descricao() {
        return descricao;
    }
}
