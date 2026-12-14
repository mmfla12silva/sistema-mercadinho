# Identidade visual, layout e tema por loja (UX-02, issue #40)

Registro da especificação compartilhada entre Web, PWA, Desktop (Electron) e Mobile. Código: `packages/contracts/src/tema.ts`
(regras puras), `apps/web/src/{layout,tema}` (Web, PWA e Desktop), `apps/mobile/src/{tema.ts,dominio/tema.ts,telas}` (Mobile)
e `apps/api/.../tema` (API).

## Pendência de validação com a loja

O primeiro critério da issue exige validar **com a loja** três referências navegáveis e registrar a decisão. Isso não pôde ser
feito pelo desenvolvimento: **as cores e as estruturas abaixo são a proposta inicial, ainda não aprovada**. As três referências
já existem como telas navegáveis para a sessão de validação:

| Referência | Onde navegar |
|---|---|
| PDV Desktop | `apps/desktop` (ou `apps/web` com a ponte do Electron): aba PDV, cabeçalho com operador, terminal e turno, barra inferior com total, atalhos e pagamento |
| Contagem de estoque em Mobile/PWA | `apps/mobile` (aba Contagem) e `apps/web` em tela estreita (aba Contagem, navegação inferior) |
| Gestão Web com seletor de tema | `apps/web`, perfil com `LOJA_CONFIGURAR`: aba Aparência |

Registrar abaixo, depois da sessão com a loja:

| Data | Participantes | Decisão (cor primária, estrutura, ajustes) | Referência (print ou gravação) |
|---|---|---|---|
| _pendente_ | _pendente_ | _pendente_ | _pendente_ |

Enquanto não houver decisão, vale o padrão: verde petróleo `#0F766E`, azul-escuro `#0F172A`, cinza-claro `#F8FAFC`.

## Tokens

| Token | Valor | Uso |
|---|---|---|
| Primária (tema da loja) | `#0F766E` (padrão) | fundo de botões primários, links, item selecionado, contorno de foco |
| Sobre a primária | `#FFFFFF` | texto dos botões primários |
| Escura | `#0F172A` | texto, cabeçalho |
| Fundo claro | `#F8FAFC` | fundo das telas |
| Erro / Sucesso / Alerta / Sincronizando | `#B3261E` / `#166534` / `#8A4B00` / `#1D4ED8` | estados; **não mudam com o tema**; sempre com ícone e rótulo (`✖ ✔ ⚠ ↻ ⏸`) |
| Alvos de toque | mínimo 44 px (Web) e 48 dp (Mobile) | botões e campos |
| Movimento | 150 a 450 ms, desligado com `prefers-reduced-motion` | menu, troca de tema, realce de linha do carrinho |

Da primária derivam: hover (25% de azul-escuro), fundo de item selecionado (12% da cor sobre branco) e foco. Só esses mudam com o
tema. Fonte: `system-ui` (Web) e a do sistema (Mobile).

## Regra de contraste da cor primária

A cor é usada como fundo de botão (texto branco) e como texto de link (sobre `#F8FAFC`). Por isso a **razão de contraste
mínima é 4,5:1 nos dois usos** (WCAG 2.1 AA, texto normal). A regra roda na prévia (cliente) e na API (`TemaService`), que
recusa com `400 CONTRASTE_INSUFICIENTE`. A cor padrão tem 5,47:1 com branco e 5,23:1 com o fundo claro. Cor clara (amarelo, cinza-claro) não é aceita.

## Layout por canal

| Canal | Estrutura |
|---|---|
| Web (tela larga) | Cabeçalho fixo com marca completa e loja; menu lateral recolhível (preferência lembrada no aparelho); rodapé compacto fixo com conexão e sincronização |
| PWA | Mesma aplicação Web. Em tela estreita o menu vira navegação inferior fixa e a marca fica compacta; rodapé com modo offline e pendências; respeita áreas seguras e some a barra inferior com o teclado aberto |
| Desktop | Cabeçalho com operador, terminal e turno. Barra inferior do PDV fixa com total, atalhos (F2 pagamento, F6 balança, F9 reimprimir, F10 fechar turno) e pagamento, acima do rodapé de status. Foco do leitor volta ao campo de código após cada item |
| Mobile | Cabeçalho compacto com marca. Navegação inferior fixa (Contagem, Recebimento, Fila); em tarefa (produto escolhido) a barra mostra Cancelar e a ação principal. Respeita área segura e teclado |

O cabeçalho, a navegação e o rodapé são fixos e o conteúdo desconta as alturas (`--cabecalho-h`, `--rodape-h`, `--nav-h`), então
nada fica encoberto. Um único `<nav aria-label="Áreas">` serve às duas formas (lateral e inferior), sem menu duplicado.

## Tema por loja

- `GET /api/v1/lojas/{lojaId}/tema`: qualquer usuário da loja. Sem gravação devolve `#0F766E`, `versao: 0`.
- `PUT /api/v1/lojas/{lojaId}/tema` `{ versao, corPrimaria }`: exige `LOJA_CONFIGURAR`. Versão velha dá `409 VERSAO_DESATUALIZADA`.
  Restaurar o padrão é gravar `#0F766E`. Auditado (`LOJA_TEMA_ALTERADO`) com valor anterior e novo. Migração `V27__tema_loja.sql`.
- Configurações → Aparência (Web, PWA e Desktop): seletor e campo hexadecimal, prévia imediata na própria interface, Cancelar,
  Restaurar padrão e Confirmar e gravar. Sem conexão a gravação fica bloqueada com a explicação.
- Os quatro canais aplicam o tema da loja ao entrar. A última versão válida fica no aparelho, por loja
  (`mercadinho:tema:v1:<loja>`), e vale sem rede; sem cópia, volta ao padrão. Cópia corrompida ou sem contraste é descartada. A
  chave não leva o usuário (cor não é dado pessoal), então o logout e a limpeza por escopo não a apagam; a tela de entrada usa o
  tema da última loja do aparelho.
- O Mobile só **carrega** o tema; a escolha da cor é feita na Web/Desktop por quem tem permissão.

## Marca

Símbolo "M" sobre a cor primária, em duas versões com a mesma proporção: **completa** (símbolo e nome, cabeçalhos largos e tela
de entrada) e **compacta** (só o símbolo, cabeçalhos estreitos, barra do Mobile). É a marca padrão, usada quando a loja não
fornece arquivo. Ícone do aplicativo: `apps/web/public/icons/` (SVG, 192, 512 e maskable, sempre na cor padrão: o ícone instalado
não muda com o tema). Envio de logotipo próprio da loja não faz parte desta entrega.

## Evidência no Electron (Desktop)

`apps/desktop/e2e/tema.mjs` (também em `npm run e2e -w @mercadinho/desktop`) abre o Electron de verdade contra uma API simulada e
confere: cabeçalho com operador, terminal e turno; cabeçalho, menu e rodapé fixos com o conteúdo abaixo deles; tema da loja vindo
da API em botões e itens selecionados; prévia, cor sem contraste recusada, Cancelar e gravação com a versão lida; reabertura com a
API fora do ar usando a cópia do aparelho; retorno ao padrão sem cópia; transições desligadas com `prefers-reduced-motion`.
**Continua sem evidência:** Mobile em aparelho/Expo, teclado de tela, áreas seguras e leitor físico.
