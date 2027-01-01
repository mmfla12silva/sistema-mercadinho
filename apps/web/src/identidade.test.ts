// @vitest-environment node
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { paletaDoTema, variaveisCss } from '@mercadinho/contracts';

const css = readFileSync(join(__dirname, 'styles.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
const valores = (propriedade: string) => [...css.matchAll(new RegExp(`(?<![-\\w])${propriedade}:\\s*([^;}]+)`, 'g'))].map((m) => m[1]!.trim());

describe('identidade visual "Floresta com etiqueta" (MERC-REV-025)', () => {
  it('os tokens ficam num só lugar, com os valores aprovados', () => {
    expect(css.match(/:root/g)).toHaveLength(1);
    for (const token of ['--fundo: #f4f1e8', '--superficie: #fffefa', '--cabecalho: #faf6ea', '--linha: #ddd6c1', '--etiqueta: #f1e2b0',
      '--t-xs: 0.75rem', '--t-sm: 0.875rem', '--t-base: 1rem', '--t-lg: 1.25rem', '--t-xl: 1.5rem', '--t-total: 2.25rem',
      '--raio: 0.375rem', '--raio-g: 0.625rem']) {
      expect(css).toContain(`${token};`);
    }
    expect(css).not.toContain('--fl-');
  });

  it('o fundo de papel não é sobrescrito pelo tema da loja, aplicado em tempo de execução', () => {
    expect(css).toContain('color: var(--cor-texto); background: var(--fundo);');
    const doTema = Object.keys(variaveisCss(paletaDoTema('#1d4ed8')));
    for (const token of ['--fundo', '--superficie', '--cabecalho', '--linha', '--etiqueta']) expect(doTema).not.toContain(token);
    expect(css).not.toContain('var(--cor-fundo)');
  });

  it('sem sombra, o cartão se separa do fundo pela linha', () => {
    expect(css).toMatch(/\.gestao__cartao, \.gestao__cartao--fixo \{[^}]*border: 1px solid var\(--linha\);/);
  });

  it('todo tamanho de letra vem da escala', () => {
    // clamp() do menu inferior acompanha a largura do aparelho; inherit só repete o do pai
    expect(valores('font-size').filter((v) => !/^(var\(--t-(xs|sm|base|lg|xl|total)\)|inherit|clamp\(.*\))$/.test(v))).toEqual([]);
  });

  it('cantos só dos dois raios (e círculo)', () => {
    const parte = '(var\\(--raio(-g)?\\)|0|50%|inherit)';
    expect(valores('border-radius').filter((v) => !new RegExp(`^${parte}( ${parte})*$`).test(v))).toEqual([]);
  });

  it('não restam enfeites: código de barras, picote, linha dupla, degradê, caixa alta nem serifa', () => {
    // a única caixa alta é a do código hexadecimal da cor, na tela de Aparência
    expect(css.replace(/width: 9rem; text-transform: uppercase;/, '')).not.toMatch(/linear-gradient|\bdouble\b|text-transform: uppercase|Palatino|Georgia/);
    // tracejado só onde indica estado (pendente, sem dados), nunca como enfeite
    const tracejados = [...css.matchAll(/([^{}]+)\{[^{}]*dashed[^{}]*\}/g)].map((m) => m[1]!.trim()).filter((s) => !/data-estado/.test(s));
    expect(tracejados).toEqual([]);
  });

  it('só janelas, listas suspensas e o menu aberto têm sombra projetada', () => {
    const projetadas = [...css.matchAll(/([^{}]+)\{[^{}]*?box-shadow:\s*([^;}]+)/g)]
      .filter((m) => !/^(none|inset|0 0 0 |0 1px 0 )/.test(m[2]!.trim()))
      .map((m) => m[1]!.trim())
      .filter((s) => !/janela|modal|opcoes|data-mais|tabela|aria-selected/.test(s));
    expect(projetadas).toEqual([]);
    expect(css).not.toContain('--sombra-1');
  });
});

describe('uma regra por seletor e espaços da escala (MERC-REV-025)', () => {
  /** [@media, seletor, corpo] de cada regra da folha (sem os passos das animações). */
  const regras = () => {
    const saida: { media: string; seletor: string; corpo: string }[] = [];
    const pilha: string[] = [];
    let inicio = 0;
    for (let i = 0; i < css.length; i++) {
      if (css[i] === '{') {
        pilha.push(css.slice(inicio, i).trim());
        inicio = i + 1;
      } else if (css[i] === '}') {
        const seletor = pilha.pop() ?? '';
        if (!seletor.startsWith('@') && seletor !== 'from' && seletor !== 'to') {
          saida.push({ media: pilha.filter((p) => p.startsWith('@media')).join(' '), seletor, corpo: css.slice(inicio, i) });
        }
        inicio = i + 1;
      }
    }
    return saida;
  };

  it('nenhum seletor é declarado duas vezes no mesmo @media', () => {
    const chaves = regras().flatMap((r) => r.seletor.split(/,\s*(?![^()]*\))/).map((s) => `${r.media} ${s.trim()}`));
    expect(chaves.filter((c, i) => chaves.indexOf(c) !== i)).toEqual([]);
  });

  it('margens, respiros e vãos vêm da escala de espaço', () => {
    const soltos = regras().flatMap((r) => [...r.corpo.matchAll(/(?<![-\w])((?:margin|padding)(?:-\w+)?|(?:row-|column-)?gap):\s*([^;]+)/g)]
      // medidas calculadas (alturas das barras fixas, área segura) e o "esconder só para a visão" ficam fora
      .filter((m) => /[1-9]\d*(\.\d+)?(rem|px|em)|0\.\d+(rem|px|em)/.test(m[2]!.replace(/(calc|env|var)\([^()]*(\([^()]*\))?[^()]*\)/g, '')))
      .map((m) => `${r.seletor} { ${m[1]}: ${m[2]!.trim()} }`));
    expect(soltos).toEqual([]);
  });
});

describe('clientes encontrados no pagamento', () => {
  it('a lista não mostra marcadores e cada cliente ocupa a largura toda, alinhado à esquerda', () => {
    expect(css).toMatch(/\.pdv__cliente ul \{[^}]*list-style: none;/);
    expect(css).toMatch(/\.pdv__cliente li button \{[^}]*width: 100%;[^}]*text-align: left;/);
  });
});

describe('demais telas (MERC-REV-025, etapa 3)', () => {
  it('a cor da loja não fica escrita à mão: links e seleções seguem o tema', () => {
    expect(css).not.toMatch(/rgba\(15, 118, 110|var\(--primaria/);
    expect(css.match(/#0f766e/g)).toHaveLength(2); // só os padrões de --cor-primaria e --cor-foco
  });

  it('a Aparência não alarga a página no celular', () => {
    expect(css).toMatch(/\.aparencia \{[^}]*grid-template-columns: minmax\(0, 1fr\);/);
    expect(css).toMatch(/input\[type='file'\] \{[^}]*max-width: 100%;/);
  });

  it('o formulário de gestão não alarga a página em 320 px', () => {
    expect(css).toMatch(/\.gestao__form \{[^}]*grid-template-columns: minmax\(0, 1fr\);/);
  });

  it('a amostra do logotipo usa o fundo do cabeçalho real', () => {
    expect(css).toMatch(/\.logo-loja__amostra--cabecalho \{ background: var\(--cabecalho\); \}/);
    expect(css).not.toContain('logo-loja__amostra--escura');
  });
});

describe('o menu também é um grupo de abas', () => {
  it('o item ativo do menu não herda o sublinhado das abas', () => {
    expect(css).toMatch(/\.shell__nav button\[aria-pressed='true'\] \{[^}]*box-shadow: none;/);
  });
});

describe('estados preenchidos (MERC-REV-025)', () => {
  it('a devolução com itens não alarga a página no celular', () => {
    expect(css).toMatch(/\.devolucao__busca, \.devolucao__form \{[^}]*grid-template-columns: minmax\(0, 1fr\);/);
    expect(css).toMatch(/\.devolucao label \{[^}]*grid-template-columns: minmax\(0, 1fr\);/);
    expect(css).toMatch(/\.devolucao__itens li \{[^}]*grid-template-columns: minmax\(0, 1fr\);[^}]*overflow-wrap: anywhere;/);
  });

  it('o rótulo do menu inferior com contador quebra a linha em vez de cobrir o vizinho', () => {
    expect(css).toMatch(/\n {2}\.shell__rotulo \{ max-width: 100%; text-align: center; \}/);
  });

  it('o aviso de sem conexão fica abaixo do cabeçalho fixo, e no celular rola com a página', () => {
    expect(css).toMatch(/\n\.faixa-rede \{[^}]*top: var\(--cabecalho-h\);/);
    expect(css).toMatch(/\n {2}\.faixa-rede \{ position: static; \}/);
  });
});

describe('um aviso de sem conexão no PDV', () => {
  it('o PDV tem o próprio aviso, e o geral não se repete em cima dele', () => {
    expect(css).toMatch(/\.shell:has\(\.pdv\) \.faixa-rede \{ display: none; \}/);
  });
});

describe('rodapé de status no celular (MERC-REV-025)', () => {
  it('o texto das pendências quebra a linha em vez de ser cortado', () => {
    expect(css).toMatch(/\n {2}\.shell__rodape \{[^}]*flex-wrap: wrap;[^}]*white-space: normal;/);
  });

  it('só fica mais alto quando há o que avisar, e o conteúdo desconta a altura', () => {
    expect(css).toMatch(/\.shell:has\(\.shell__rodape\[data-estado='erro'\]\)[^{]*\{ --rodape-h: 2\.75rem; \}/);
    expect(css).toMatch(/\.shell:has\(\.shell__rodape > span:nth-child\(3\)\) \{ --rodape-h: 3\.5rem; \}/);
  });
});

describe('barra de total em 320 px', () => {
  it('o total divide a linha com Pagamento, e os outros botões ficam juntos na de baixo', () => {
    expect(css).toMatch(/\n {2}\.pdv__total \.botao-primario \{ flex-basis: 7rem; padding: 0 var\(--esp-2\); \}/);
    expect(css).toMatch(/\n {2}\.pdv__total button:not\(\.botao-primario\) \{ flex-basis: 5\.5rem; \}/);
  });
});

describe('aviso de sem conexão no celular', () => {
  it('a parte complementar some da tela, mas continua para o leitor de tela', () => {
    expect(css).toMatch(/\n {2}\.faixa-rede__extra \{[^}]*position: absolute;[^}]*clip-path: inset\(50%\);/);
    expect(css).not.toMatch(/\.faixa-rede__extra \{[^}]*display: none/);
  });
});
