# Identidade visual, layout e tema por loja (UX-02, issue #40)

Registro da especificação compartilhada entre Web, PWA, Desktop (Electron) e Mobile. Código: `packages/contracts/src/tema.ts`
(regras puras), `apps/web/src/{layout,tema}` (Web, PWA e Desktop), `apps/mobile/src/{tema.ts,dominio/tema.ts,telas}` (Mobile)
e `apps/api/.../tema` (API).

## Pendência de validação com a loja

O primeiro critério da issue exige validar **com a loja** três referências navegáveis e registrar a decisão. Isso não pôde ser
feito pelo desenvolvimento: **a direção "Floresta com etiqueta" (MERC-REV-025) foi escolhida no projeto, mas ainda não validada com a loja**. As três referências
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

Enquanto não houver decisão da loja, vale a direção "Floresta com etiqueta" com a cor padrão verde petróleo `#0F766E`.

## Tokens (Web, PWA e Desktop)

Todos ficam num único bloco `:root` no início de `apps/web/src/styles.css`. `apps/web/src/identidade.test.ts` cobra o que está aqui.

| Token | Valor | Uso |
|---|---|---|
| `--cor-primaria` (tema da loja) | `#0F766E` (padrão) | botões primários, links, item selecionado, foco; o menu e o rodapé são tons escuros derivados dela |
| `--cor-sobre-primaria` | `#FFFFFF` | texto dos botões primários |
| `--cor-texto` / `--texto-suave` | `#0F172A` / `#475569` | texto |
| `--fundo` | `#F4F1E8` | fundo das telas (papel) |
| `--superficie` | `#FFFEFA` | cartões, campos, janelas |
| `--cabecalho` / `--linha` | `#FAF6EA` / `#DDD6C1` | cabeçalho e linhas de 1 px |
| `--etiqueta` / `--etiqueta-tinta` | `#F1E2B0` / `#2A2108` | etiqueta de preço, a única marca própria da interface |
| `--fonte-mono` | `ui-monospace`, Cascadia Mono, Consolas | preços, quantidades e total |
| Letra | 12, 14, 16, 20, 24 e 36 px (`--t-xs` a `--t-total`) | nenhum outro tamanho; exceção: o rótulo do menu inferior acompanha a largura do aparelho |
| Espaço | 4, 8, 12, 16, 24 e 32 px (`--esp-1` a `--esp-6`) | escala de referência |
| Cantos | 6 px (`--raio`, campos e botões) e 10 px (`--raio-g`, superfícies) | além deles, só círculo |
| Sombra | só no que flutua (janelas, lista de sugestões, menu "Mais") | superfícies se separam pela borda |
| Erro / Sucesso / Alerta / Sincronizando | `#B3261E` / `#166534` / `#8A4B00` / `#1D4ED8` | estados; **não mudam com o tema**; sempre com ícone e rótulo (`✖ ✔ ⚠ ↻ ⏸`) |
| Alvos de toque | mínimo 44 px (Web) e 48 dp (Mobile) | botões e campos |
| Movimento | até 450 ms, desligado com `prefers-reduced-motion`; pressionar encolhe a 97% | realce só com mouse; nada se desloca no hover |

**Sem enfeites:** nada de código de barras desenhado, picote, entalhe, linha dupla, degradê, título em caixa alta espaçada ou
serifa. Borda tracejada só indica estado (pendente, sem dados).

Da primária derivam: hover (25% de azul-escuro), fundo de item selecionado (12% da cor sobre branco) e foco. Fonte: `system-ui`
(Web) e a do sistema (Mobile). O tema da loja também publica `--cor-fundo` (`#F8FAFC`), que a Web não usa mais como fundo.

### PDV e Produtos

- Cartão de produto: nome em 14 px (600), etiqueta de preço embaixo em `--fonte-mono`, altura mínima de 88 px, vão de 8 px.
- Carrinho e total num painel só; total em 36 px mono (24 px no celular) e Pagamento com 48 px de altura.
- Listagem de produtos: tabela num cartão com linhas de 1 px, linhas de pelo menos 44 px e "Novo produto" como botão principal.
- No `styles.css`, as duas telas têm uma seção cada: um seletor aparece uma vez por `@media` e os espaços vêm da escala.

### Organização do `styles.css`

A folha inteira segue a mesma regra: cada seletor aparece uma vez por `@media`, e `margin`, `padding` e `gap` vêm da escala.
As seções são por componente (base, estrutura fixa, formulários, painel, gestão, PDV e Produtos). Ao mudar um componente,
altere a regra que já existe em vez de acrescentar outra mais abaixo. O Mobile não mudou.

## Regra de contraste da cor primária

A cor é usada como fundo de botão (texto branco) e como texto de link (sobre `#F8FAFC`). Por isso a **razão de contraste
mínima é 4,5:1 nos dois usos** (WCAG 2.1 AA, texto normal). A conta usa `#F8FAFC`, um pouco mais claro que o papel da
tela (`#F4F1E8`): uma cor no limite pode ficar um pouco abaixo de 4,5:1 em link solto sobre o papel. A regra roda na prévia (cliente) e na API (`TemaService`), que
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
não muda com o tema).

## Logotipo próprio da loja

Sem arquivo, vale a marca padrão acima. A loja pode enviar o próprio logotipo:

- **Formatos e limites:** PNG (até 2048 x 2048 px) ou SVG, até 512 KB. A API confere de novo (`LogoService`): assinatura e dimensões do
  PNG lidas sem decodificar os pixels; SVG em UTF-8 sem script, evento (`onload`...), `foreignObject`, `image`, `use`, `data:`,
  `javascript:`, DOCTYPE/entidade nem referência externa (só `#id` interno, como gradientes). Recusa com `400 LOGO_*`.
- **API:** `GET /api/v1/lojas/{lojaId}/logo` (qualquer usuário da loja; arquivo em base64, `versao`, `personalizado`),
  `PUT` `{ versao, tipo, dados }` e `DELETE ?versao=N` (marca padrão), os dois com `LOJA_CONFIGURAR`. Versão velha dá
  `409 VERSAO_DESATUALIZADA`. Auditado (`LOJA_LOGO_ALTERADO`). Migração `V28__loja_logo.sql`.
- **Configurações → Aparência → Logotipo da loja (Web, PWA e Desktop):** escolher o arquivo, ver as versões **completa e compacta**
  sobre o fundo do cabeçalho e sobre o da entrada, Cancelar, Restaurar marca padrão (com prévia) e Confirmar e gravar.
- **Compacta:** um único arquivo; a mesma imagem em área quadrada, sem distorcer (`object-fit: contain`). A imagem fica sobre uma
  placa clara, porque o cabeçalho é escuro e o arquivo pode ter traço escuro ou fundo transparente.
- **Segurança de exibição:** o arquivo é mostrado só como imagem (`<img src="data:...">`), nunca como documento, então um SVG não executa script.
- **Offline:** a última versão válida fica no aparelho por loja (`mercadinho:logo:v1:<loja>`), como o tema; cópia corrompida ou de tipo
  inválido é descartada e volta à marca padrão. A tela de entrada usa o logotipo da última loja do aparelho.
- **Mobile:** só carrega e exibe. O componente `Image` do React Native não desenha SVG sem biblioteca nativa; o Mobile mostra o **PNG** da loja e,
  com um SVG, usa a marca padrão (o SVG segue valendo nos outros canais). Quem envia o arquivo é a Web/PWA/Desktop. Sem evidência em aparelho.
- **Ícone do aplicativo instalado:** continua o da marca padrão (o ícone do PWA/Desktop é fixo no pacote, não muda por loja).

## Evidência no Electron (Desktop)

`apps/desktop/e2e/tema.mjs` (também em `npm run e2e -w @mercadinho/desktop`) abre o Electron de verdade contra uma API simulada e
confere: cabeçalho com operador, terminal e turno; cabeçalho, menu e rodapé fixos com o conteúdo abaixo deles; tema da loja vindo
da API em botões e itens selecionados; prévia, cor sem contraste recusada, Cancelar e gravação com a versão lida; reabertura com a
API fora do ar usando a cópia do aparelho; retorno ao padrão sem cópia; transições desligadas com `prefers-reduced-motion`; e o logotipo da
loja: recusa de tipo, prévia sem gravar, gravação com a versão lida, cabeçalho com a imagem, cópia local sem API e restauração da marca padrão.
**Continua sem evidência:** Mobile em aparelho/Expo, teclado de tela, áreas seguras e leitor físico.

## Auditoria dos critérios mensuráveis (navegador, API real)

Conferida em 2026-12-17 no Web, com Chrome e API real em pilha isolada, em celular (375 px), tablet (768 px) e desktop
(1280 px):

| Critério | Resultado |
|---|---|
| Cabeçalho e barra inferior fixos sem encobrir conteúdo | PDV, Clientes, Aparência e Financeiro nos três tamanhos, sem rolagem horizontal. **Defeito achado e corrigido**: abaixo de 56 rem a barra de total do PDV é fixa e o conteúdo não reservava a altura dela; no tablet a última linha do carrinho ficava escondida (a barra quebra em mais linhas). Agora a altura medida vira `--pdv-total-h` e vira espaço no fim da página (`useReservaBarraFixa`, com teste) |
| Foco do leitor no PDV | Depois de cada item incluído (8 leituras, incluindo `3*código` e item repetido) o foco continua no campo de leitura, nos três tamanhos |
| Foco visível por teclado | 24 elementos percorridos com Tab no PDV, todos com contorno de 3 px e 2 px de distância |
| Contraste | Botão primário 5,47:1; link 5,47:1; item de menu selecionado 20,97:1; erro 15,61:1, sucesso 15,90:1, alerta 10,08:1; rodapé de conexão e sincronização 15,88:1. Com os temas `#1D4ED8`, `#7C2D12` e `#4D7C0F` o link ficou em 6,70, 9,37 e 4,99; `#FACC15` é recusado pela API (`CONTRASTE_INSUFICIENTE`) |
| Movimento reduzido | Com `prefers-reduced-motion: reduce`, transições dos botões em `0s` e nenhuma animação |

**Continua sem evidência** (dependem de pessoas ou aparelho): validação das três referências com a loja, Mobile em
aparelho ou Expo, teclado de tela, áreas seguras reais e leitor físico.
