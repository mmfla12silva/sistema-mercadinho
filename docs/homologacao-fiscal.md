# Homologação fiscal (FISC-01, #14)

Matriz de cenários do ciclo do documento fiscal da venda. O ciclo está implementado e testado contra um **emissor
simulado**; o emissor real, a UF, o regime e a contingência dependem da descoberta fiscal (DISC-02, #2, em aberto).
Enquanto ela não decidir, o emissor padrão é `desativado` e a API recusa a emissão com `FISCAL_NAO_CONFIGURADO`.

## Decisão pendente: o card é aplicável?

O critério de aceite aceita "decisão documentada de que o card é inaplicável". Essa decisão é do responsável fiscal
com o contador (DISC-02) e **não foi tomada**. Se a loja não precisar emitir documento fiscal no piloto, registre aqui
a decisão, com data e responsável, e deixe `mercadinho.fiscal.emissor=desativado`. Se precisar, a homologação abaixo
vale para o emissor escolhido.

| Decisão | Responsável | Data | Resultado |
|---|---|---|---|
| O piloto emite documento fiscal? | _pendente_ | _pendente_ | _pendente_ |

## Regras do ciclo

- **Um documento por venda.** `fiscal_documento` tem `unique (loja_id, venda_id)` e uma `correlacao` fixa enviada ao
  emissor; reprocessar nunca cria outro documento, e o adaptador do emissor deve ser idempotente por correlação.
- **Retorno incerto.** Perda de retorno deixa o documento `INCERTO`. A API **consulta o emissor pela correlação antes
  de qualquer novo envio** e só reenvia se o emissor disser que não recebeu. Consulta sem resposta mantém o estado e
  responde `409 RETORNO_INCERTO`. Envio interrompido por queda do processo fica `ENVIANDO` e segue a mesma regra.
- **Rejeição.** Fica `REJEITADO` com o motivo; depois de corrigir a causa, emitir de novo reenvia com a mesma correlação.
- **Cancelamento.** Só para venda cancelada no PDV (PDV-03) e documento `AUTORIZADO`. Recusa do emissor mantém o
  documento autorizado, com o motivo no histórico. Retorno perdido vira `CANCELAMENTO_INCERTO` e segue a regra de consulta.
- **Auditoria.** Cada envio, consulta, reconciliação e cancelamento grava evento imutável (operador, resultado) e
  auditoria da loja.

## Matriz de cenários

Evidência: `apps/api/src/test/java/br/com/mercadinho/api/fiscal/FiscalIntegracaoTest.java` (emissor simulado,
PostgreSQL isolado). A coluna "Validação fiscal" é preenchida pelo responsável fiscal no emissor real.

| # | Cenário | Resultado esperado | Teste automatizado | Validação fiscal |
|---|---|---|---|---|
| 1 | Emissão de venda concluída | `AUTORIZADO`, com número, chave, protocolo e vínculo com a venda | `emissaoVinculaVendaDocumentoEStatusEReprocessarNaoDuplica` | pendente |
| 2 | Reprocessar/reenviar a emissão | Mesmo documento, nenhuma chamada nova | idem | pendente |
| 3 | Emissões simultâneas da mesma venda | Um único documento no emissor | `emissoesSimultaneasGeramUmUnicoDocumento` | pendente |
| 4 | Rejeição na emissão | `REJEITADO` com motivo; correção e reenvio autorizam sem duplicar | `rejeicaoFicaRegistradaECorrigidaReenviaSemDuplicarDocumento` | pendente |
| 5 | Retorno perdido, emissor não recebeu | `INCERTO`; consulta antes; reenvio único | `retornoPerdidoAntesDoEmissorConsultaEReenviaUmaVez` | pendente |
| 6 | Retorno perdido, emissor processou | `INCERTO`; consulta reconcilia para `AUTORIZADO` sem novo envio | `retornoPerdidoDepoisDoEmissorReconciliaPelaConsultaSemNovoEnvio` | pendente |
| 7 | Consulta também indisponível | `409 RETORNO_INCERTO`; nada é reenviado | `consultaIndisponivelNaoReenviaEMantemOEstadoIncerto` | pendente |
| 8 | Queda do processo durante o envio | Tratado como incerto; envio recente em curso não é duplicado | `envioInterrompidoPorQuedaDoProcessoEhTratadoComoIncerto` | pendente |
| 9 | Cancelamento de venda cancelada | Documento `CANCELADO`; repetir não muda nada | `cancelamentoExigeVendaCanceladaEDocumentoAutorizado` | pendente |
| 10 | Cancelamento recusado pelo emissor | Documento segue `AUTORIZADO`; repetição possível | `cancelamentoRejeitadoMantemODocumentoAutorizadoEPodeSerRepetido` | pendente |
| 11 | Cancelamento com retorno perdido | `CANCELAMENTO_INCERTO`; consulta antes de repetir | `cancelamentoComRetornoPerdidoConsultaAntesDeRepetir`, `cancelamentoPerdidoAntesDoEmissorReenviaDepoisDaConsulta` | pendente |
| 12 | Cancelar com emissão incerta | Recusado até consultar | `cancelarComEmissaoIncertaExigeConsultaPrimeiro` | pendente |
| 13 | Venda cancelada antes da emissão | Não gera documento | `vendaCanceladaAntesDaEmissaoNaoGeraDocumento` | pendente |
| 14 | Devolução parcial | Não cancela o documento (tratamento fiscal pendente, abaixo) | `devolucaoParcialNaoCancelaODocumento` | pendente |
| 15 | Permissão e loja | Validadas na API; cancelar exige `ESTORNO_APROVAR` | `permissaoELojaSaoValidadasNaApi` | n/a |
| 16 | Imutabilidade | Banco impede apagar documento e alterar eventos | `bancoProtegeDocumentosEEventos` | n/a |

## Pendências para o responsável fiscal

1. Escolher e homologar o emissor real (novo adaptador de `EmissorFiscal`) e repetir a matriz nele; o simulado não tem valor fiscal.
2. Definir o tratamento fiscal de **devolução parcial** (hoje o documento original é mantido e nada é emitido).
3. Definir prazo e regras de cancelamento do emissor e como tratar cancelamento recusado fora do prazo.
4. Definir contingência de emissão (#30, PDV-04): hoje, sem emissor ou sem resposta, o documento fica pendente ou incerto e a API não inventa documento.
5. Integrar a emissão ao fim da finalização da venda e às telas/impressão do comprovante (fora desta entrega).
