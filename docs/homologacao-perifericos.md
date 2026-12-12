# Periféricos do caixa no Desktop (DESK-02, issue #22)

Este documento registra o que foi implementado, como configurar cada terminal e o roteiro para homologar os
equipamentos reais. **Nenhum equipamento físico foi usado nesta entrega**: o que está verificado é o software contra
simuladores. A homologação em hardware segue pendente e é critério de aceite da issue.

## Configuração do terminal

Em `config.json`, na pasta de dados do aplicativo (`%APPDATA%\Sistema Mercadinho\config.json`), chave `perifericos`:

```json
{
  "apiUrl": "http://servidor:8080",
  "perifericos": {
    "colunas": 48,
    "paginaCodigo": 3,
    "impressora": { "tipo": "rede", "host": "192.168.0.50", "porta": 9100 },
    "gaveta": { "viaImpressora": true },
    "balanca": { "porta": "COM4", "baud": 9600, "protocolo": "toledo-prix" }
  }
}
```

| Chave | Valores aceitos |
|---|---|
| `impressora` | `{"tipo":"rede","host","porta"}` (TCP, padrão 9100) ou `{"tipo":"caminho","caminho":"COM3"}`, `LPTn` ou compartilhamento Windows `\\\\servidor\\nome`. Outros caminhos são ignorados. |
| `gaveta` | `{"viaImpressora":true}`: pulso ESC/POS no conector da impressora. Exige impressora configurada. |
| `balanca` | porta `COMn`, `baud` (1200 a 115200) e `protocolo` `toledo-prix` ou `texto`. |
| `colunas` | 24 a 64 (58 mm: 32; 80 mm: 42 ou 48). `paginaCodigo`: número do `ESC t` da página PC860 no modelo (padrão 3). |

Sem a chave, o periférico fica "não configurado" e o PDV segue funcionando (venda dinheiro sem gaveta, sem cupom).
O leitor de código de barras não tem configuração: ele "digita" como teclado.

## Comportamento garantido por teste

- A venda é registrada pela API **antes** de imprimir. Falha, desconexão ou travamento da impressora (limite de 8 s) só
  muda o aviso do PDV; a tela oferece **Reimprimir (F9)** e **F9** na tela de venda reimprime a última venda do turno
  (buscada na API, funciona depois de reiniciar o terminal).
- Reimprimir usa os dados da venda registrada, sai marcado "REIMPRESSÃO", **não abre a gaveta** e não chama nenhuma
  operação de venda, pagamento, estoque ou caixa.
- A gaveta abre junto com o cupom da venda com dinheiro, quando configurada.
- O renderer não envia bytes à impressora: o IPC recebe só os dados do comprovante, valida formato e limites, e o
  texto é higienizado (caracteres de controle descartados, então nada digitado vira comando).
- Retorno incerto da venda (rede, timeout): o carrinho fica travado, a mesma `chaveOperacao` é reenviada e, em
  cartão ou Pix, a venda é consultada pela referência antes de reenviar.

## Roteiro de homologação em equipamento (pendente)

Para cada modelo da loja, registrar modelo, versão, data e responsável. Antes: confirmar com a loja o inventário (#2).

| Teste | Passos | Resultado esperado |
|---|---|---|
| Leitor | Em **PDV**, ler 20 códigos reais, inclusive um inexistente e leituras em sequência rápida. | Itens entram na ordem; desconhecido não altera o carrinho. |
| Impressora: página de teste | Aba **Periféricos** (perfil gerente) > Imprimir teste. | Acentos legíveis (se não, ajustar `paginaCodigo`), largura correta, corte. |
| Impressora: venda | Vender em dinheiro, cartão e Pix. | Cupom com número, itens, pagamento e troco iguais à venda no Web. |
| Falha de impressora | Desligar ou desconectar durante a venda; depois religar e tecle F9. | Venda registrada uma vez; aviso de falha; reimpressão sem nova baixa de estoque ou movimento de caixa. |
| Gaveta | Venda em dinheiro; reimpressão; Abrir gaveta na aba Periféricos. | Abre na venda em dinheiro; não abre na reimpressão. |
| Balança (se no piloto) | F6 com peso estável, instável, sobrecarga e cabo solto; vender item KG. | Peso em kg com 3 casas; erros explicados; digitação manual segue possível. |
| Turno completo | Abrir turno, vender, falhar impressão, reimprimir, fechar turno. | Esperado do fechamento e estoque batem com o Web. |

## Pendências e limites conhecidos

- **Protocolo da balança.** `toledo-prix` (ENQ, resposta STX + 5 dígitos em gramas + ETX) e `texto` seguem formatos
  comuns, mas o layout de cada modelo precisa ser confirmado no manual na homologação. A porta serial usa o dispositivo
  `\\.\COMn` com `mode`, sem módulo nativo; se o modelo exigir outro modo, trocar por biblioteca serial.
- **Impressão USB.** Sem driver de spooler cru: use rede (9100), porta COM virtual ou compartilhamento Windows.
- **TCP não confirma impressão.** "Enviado" significa entregue à impressora; papel acabando ou tampa aberta podem
  não ser detectados (ESC/POS de status em tempo real não foi implementado). Por isso a reimpressão fica sempre à mão.
- **Gaveta sem impressora.** A gaveta é acionada pela impressora; com a impressora fora do ar ela não abre por software
  (use a chave física). Abrir a gaveta sem venda pela aba Periféricos não é auditado na API ainda.
- **Fechamento sem impressão.** O resumo do fechamento aparece na tela; impressão dele não foi pedida e não foi feita.
- **Fiscal.** O cupom é "sem valor fiscal". A emissão fiscal (FISC-01) segue desativada até a decisão do cenário (#2).
- **Desconto, fiado e pagamento misto** não estão no PDV (fiado depende de #24, #33, #34).
