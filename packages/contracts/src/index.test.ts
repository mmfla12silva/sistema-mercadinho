import { describe, expect, it } from 'vitest';
import { clienteBalanca, clienteCaixa, clienteCatalogo, clienteClientes, clienteCompras, clienteConciliacao, clienteConfiguracao, clienteContasReceber, clienteContingencia, clienteDevolucoes, clienteDocumentosCompra, clienteEstoque, clienteFechamento, clienteFinanceiro, clienteFiscal, clienteMaquininha, clienteMigracao, clienteRelatorios, clienteSaldosAbertura, clienteVendas, consultarSaude, consultarSessao, entrar, ErroApi, sair, temPermissao } from './index';

const resposta = (status: number, corpo: unknown) =>
  (async () => new Response(JSON.stringify(corpo), { status })) as unknown as typeof fetch;

describe('consultarSaude', () => {
  it('retorna o corpo quando a API está saudável', async () => {
    const r = await consultarSaude('http://api', resposta(200, { status: 'UP', banco: 'UP' }));
    expect(r).toEqual({ status: 'UP', banco: 'UP' });
  });

  it('aceita 503 com estado degradado', async () => {
    const r = await consultarSaude('', resposta(503, { status: 'DEGRADED', banco: 'DOWN' }));
    expect(r.banco).toBe('DOWN');
  });

  it('falha em outros erros HTTP', async () => {
    await expect(consultarSaude('', resposta(500, {}))).rejects.toThrow('500');
  });
});

describe('acesso', () => {
  const sessao = {
    usuario: { id: 'u', nome: 'Op', email: 'op@teste.local' },
    loja: { id: 'l', nome: 'Loja' },
    perfil: { id: 'p', nome: 'Operador de Caixa' },
    permissoes: ['PDV_OPERAR'],
  };

  it('entrar envia credenciais e devolve a sessão', async () => {
    let corpo = '';
    const f = (async (_url: string, init?: RequestInit) => {
      corpo = String(init?.body);
      return new Response(JSON.stringify({ token: 't', expiraEm: 'x', sessao }));
    }) as unknown as typeof fetch;
    const r = await entrar({ email: 'op@teste.local', senha: 'segredo-123' }, 'http://api', f);
    expect(r.token).toBe('t');
    expect(JSON.parse(corpo)).toEqual({ email: 'op@teste.local', senha: 'segredo-123' });
  });

  it('traduz erro da API em ErroApi com código', async () => {
    const f = resposta(403, { codigo: 'ACESSO_NEGADO', mensagem: 'Sem permissão' });
    await expect(consultarSessao('t', '', f)).rejects.toMatchObject({ status: 403, codigo: 'ACESSO_NEGADO' });
    await expect(consultarSessao('t', '', resposta(401, {}))).rejects.toBeInstanceOf(ErroApi);
  });

  it('sair e consultarSessao usam o token Bearer', async () => {
    const cabecalhos: string[] = [];
    const f = (async (_u: string, init?: RequestInit) => {
      cabecalhos.push((init?.headers as Record<string, string>).Authorization ?? '');
      return new Response(init?.method === 'POST' ? null : JSON.stringify(sessao), { status: init?.method === 'POST' ? 204 : 200 });
    }) as unknown as typeof fetch;
    await consultarSessao('abc', '', f);
    await sair('abc', '', f);
    expect(cabecalhos).toEqual(['Bearer abc', 'Bearer abc']);
  });

  it('temPermissao reflete as permissões da sessão', () => {
    expect(temPermissao(sessao as never, 'PDV_OPERAR')).toBe(true);
    expect(temPermissao(sessao as never, 'AJUSTE_APROVAR')).toBe(false);
  });
});

describe('clienteBalanca e embalagens (CAT-02)', () => {
  it('interpreta a etiqueta com POST e devolve quantidade e total', async () => {
    const chamadas: { url: string; init?: RequestInit }[] = [];
    const leitura = { quantidade: 0.35, total: 14, saldoSuficiente: true };
    const f = (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(leitura));
    }) as unknown as typeof fetch;
    const r = await clienteBalanca('l 1', 'tok', 'http://api', f).interpretarEtiqueta('2000123003506');
    expect(r.total).toBe(14);
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/l%201/balanca/etiquetas/interpretar');
    expect(JSON.parse(String(chamadas[0]?.init?.body))).toEqual({ codigo: '2000123003506' });
  });

  it('etiqueta não reconhecida rejeita com ErroApi 404 para o PDV tentar como código comum', async () => {
    const f = (async () =>
      new Response(JSON.stringify({ codigo: 'ETIQUETA_NAO_RECONHECIDA', mensagem: 'x' }), { status: 404 })) as unknown as typeof fetch;
    await expect(clienteBalanca('l', 't', '', f).interpretarEtiqueta('7891000100103')).rejects.toBeInstanceOf(ErroApi);
  });

  it('cadastra embalagem com POST em produtos/{id}/embalagens', async () => {
    let url = '';
    let corpo = '';
    const f = (async (u: string, init?: RequestInit) => {
      url = u;
      corpo = String(init?.body);
      return new Response('{}');
    }) as unknown as typeof fetch;
    await clienteCatalogo('l', 't', '', f).adicionarEmbalagem('p', { nome: 'Caixa com 12', tipo: 'CX', fator: 12 });
    expect(url).toBe('/api/v1/lojas/l/produtos/p/embalagens');
    expect(JSON.parse(corpo)).toEqual({ nome: 'Caixa com 12', tipo: 'CX', fator: 12 });
  });
});

describe('clienteCatalogo', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('busca com filtros codificados e token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteCatalogo('loja 1', 'tok', 'http://api', f([]));
    await c.buscar({ q: 'arroz 5kg', incluirInativos: true, limite: 10 });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/produtos?q=arroz+5kg&incluirInativos=true&limite=10');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
  });

  it('busca por código codifica o código e devolve o produto', async () => {
    chamadas.length = 0;
    const produto = { id: 'p', sku: 'A', descricao: 'Arroz', unidade: 'UN', preco: 25.9, ativo: true, codigos: [] };
    const r = await clienteCatalogo('l', 't', '', f(produto)).porCodigo('78/91');
    expect(r.sku).toBe('A');
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/produtos/codigo/78%2F91');
  });

  it('altera preço com PUT e corpo JSON', async () => {
    chamadas.length = 0;
    await clienteCatalogo('l', 't', '', f({})).alterarPreco('p', 27.5, 'Reajuste');
    expect(chamadas[0]?.init?.method).toBe('PUT');
    expect(JSON.parse(String(chamadas[0]?.init?.body))).toEqual({ preco: 27.5, motivo: 'Reajuste' });
  });

  it('traduz código duplicado em ErroApi', async () => {
    const c = clienteCatalogo('l', 't', '', f({ codigo: 'CODIGO_DUPLICADO', mensagem: 'Já cadastrado' }, 409));
    await expect(c.adicionarCodigo('p', '123')).rejects.toMatchObject({ status: 409, codigo: 'CODIGO_DUPLICADO' });
  });
});

describe('clienteEstoque', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('envia o recebimento com a chave de operação e o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteEstoque('loja 1', 'tok', 'http://api', f({ id: 'r1', itens: [] }));
    await c.receber({
      chaveOperacao: 'op-1',
      itens: [{ produtoId: 'p1', quantidade: 2.5, custoUnitario: 4.2, lote: 'L1' }],
    });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/estoque/recebimentos');
    expect(chamadas[0]?.init?.method).toBe('POST');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[0]?.init?.body)).chaveOperacao).toBe('op-1');
  });

  it('consulta saldos e movimentos com filtros codificados', async () => {
    chamadas.length = 0;
    const c = clienteEstoque('l', 'tok', '', f([]));
    await c.saldos({ q: 'arroz 5kg', limite: 10 });
    await c.movimentos({ produtoId: 'p 1', deslocamento: 20 });
    await c.saldo('p/1');
    expect(chamadas.map((x) => x.url)).toEqual([
      '/api/v1/lojas/l/estoque/saldos?q=arroz+5kg&limite=10',
      '/api/v1/lojas/l/estoque/movimentos?produtoId=p+1&deslocamento=20',
      '/api/v1/lojas/l/estoque/saldos/p%2F1',
    ]);
  });

  it('registra, lista, aprova e rejeita ajustes', async () => {
    chamadas.length = 0;
    const c = clienteEstoque('l', 'tok', '', f({ id: 'a 1' }));
    await c.registrarAjuste({ chaveOperacao: 'k1', tipo: 'CONTAGEM', produtoId: 'p1', quantidade: 7, motivo: 'Contagem' });
    await c.ajustes({ status: 'PENDENTE', produtoId: 'p 1', limite: 5 });
    await c.ajuste('a/1');
    await c.aprovarAjuste('a/1');
    await c.rejeitarAjuste('a/1', 'Recontar');
    expect(chamadas.map((x) => `${x.init?.method} ${x.url}`)).toEqual([
      'POST /api/v1/lojas/l/estoque/ajustes',
      'GET /api/v1/lojas/l/estoque/ajustes?status=PENDENTE&produtoId=p+1&limite=5',
      'GET /api/v1/lojas/l/estoque/ajustes/a%2F1',
      'POST /api/v1/lojas/l/estoque/ajustes/a%2F1/aprovar',
      'POST /api/v1/lojas/l/estoque/ajustes/a%2F1/rejeitar',
    ]);
    expect(JSON.parse(String(chamadas[0]?.init?.body)).chaveOperacao).toBe('k1');
    expect(JSON.parse(String(chamadas[4]?.init?.body))).toEqual({ motivo: 'Recontar' });
    expect(chamadas[3]?.init?.body).toBeUndefined();
  });

  it('usa as rotas de lotes, perdas, política, alertas e simulação com token e parâmetros codificados', async () => {
    chamadas.length = 0;
    const c = clienteEstoque('l', 'tok', '', f({}));
    await c.lotes({ produtoId: 'p 1', incluirZerados: true, limite: 10 });
    await c.saidaSugerida('p 1', 2.5);
    await c.registrarPerda({ chaveOperacao: 'k1', produtoId: 'p1', quantidade: 1, motivo: 'AVARIA' });
    await c.definirPoliticaProduto('p1', { estoqueMinimo: 5, controlaValidade: true });
    await c.definirPoliticaValidade({ bloquearVencido: false, diasAlerta: 10 });
    await c.alertas(15);
    await c.simulacao({ horizonteDias: 14, janelaConsumoDias: 60 });
    await c.simulacao();
    expect(chamadas.map((x) => x.url)).toEqual([
      '/api/v1/lojas/l/estoque/lotes?produtoId=p+1&incluirZerados=true&limite=10',
      '/api/v1/lojas/l/estoque/produtos/p%201/saida-sugerida?quantidade=2.5',
      '/api/v1/lojas/l/estoque/perdas',
      '/api/v1/lojas/l/estoque/produtos/p1/politica',
      '/api/v1/lojas/l/estoque/politica-validade',
      '/api/v1/lojas/l/estoque/alertas?dias=15',
      '/api/v1/lojas/l/estoque/simulacao?horizonteDias=14&janelaConsumoDias=60',
      '/api/v1/lojas/l/estoque/simulacao',
    ]);
    expect(chamadas.map((x) => x.init?.method)).toEqual(['GET', 'GET', 'POST', 'PUT', 'PUT', 'GET', 'GET', 'GET']);
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[2]?.init?.body)).chaveOperacao).toBe('k1');
    expect(JSON.parse(String(chamadas[4]?.init?.body))).toEqual({ bloquearVencido: false, diasAlerta: 10 });
  });

  it('propaga a perda acima do saldo com o código da API', async () => {
    const c = clienteEstoque('l', 'tok', '', f({ codigo: 'SALDO_INSUFICIENTE', mensagem: 'x' }, 409));
    await expect(c.registrarPerda({ chaveOperacao: 'k', produtoId: 'p', quantidade: 9, motivo: 'AVARIA' })).rejects.toMatchObject({
      status: 409,
      codigo: 'SALDO_INSUFICIENTE',
    });
  });

  it('traduz erro da API em ErroApi com código', async () => {
    const c = clienteEstoque('l', 'tok', '', f({ codigo: 'CHAVE_OPERACAO_REUTILIZADA', mensagem: 'x' }, 409));
    await expect(c.receber({ chaveOperacao: 'a', itens: [] })).rejects.toMatchObject({
      status: 409,
      codigo: 'CHAVE_OPERACAO_REUTILIZADA',
    });
  });
});

describe('clienteCaixa', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('abre o turno com a chave de operação e o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteCaixa('loja 1', 'tok', 'http://api', f({ id: 't1' }));
    await c.abrirTurno({ chaveOperacao: 'ab-1', terminal: 'PDV-1', fundoInicial: 100 });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/caixa/turnos');
    expect(chamadas[0]?.init?.method).toBe('POST');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[0]?.init?.body)).fundoInicial).toBe(100);
  });

  it('lança sangria, filtra pendentes e decide com o id codificado', async () => {
    chamadas.length = 0;
    const c = clienteCaixa('l', 'tok', '', f({}));
    await c.sangrar('t/1', { chaveOperacao: 's1', valor: 250, motivo: 'Cofre' });
    await c.movimentos({ status: 'PENDENTE' });
    await c.autorizarSangria('m 1');
    await c.rejeitarSangria('m2', 'Sem comprovante');
    expect(chamadas.map((x) => x.url)).toEqual([
      '/api/v1/lojas/l/caixa/turnos/t%2F1/sangrias',
      '/api/v1/lojas/l/caixa/movimentos?status=PENDENTE',
      '/api/v1/lojas/l/caixa/movimentos/m%201/autorizar',
      '/api/v1/lojas/l/caixa/movimentos/m2/rejeitar',
    ]);
    expect(JSON.parse(String(chamadas[3]?.init?.body))).toEqual({ motivo: 'Sem comprovante' });
  });

  it('concilia, fecha o turno com a chave e consulta o fechamento', async () => {
    chamadas.length = 0;
    const c = clienteCaixa('l', 'tok', '', f({}));
    await c.conciliacao('t/1');
    await c.fecharTurno('t1', { chaveOperacao: 'f1', valorContado: 115, justificativa: 'Falta de troco' });
    await c.fechamento('t1');
    expect(chamadas.map((x) => x.url)).toEqual([
      '/api/v1/lojas/l/caixa/turnos/t%2F1/conciliacao',
      '/api/v1/lojas/l/caixa/turnos/t1/fechar',
      '/api/v1/lojas/l/caixa/turnos/t1/fechamento',
    ]);
    expect(chamadas[1]?.init?.method).toBe('POST');
    expect(JSON.parse(String(chamadas[1]?.init?.body))).toEqual({
      chaveOperacao: 'f1',
      valorContado: 115,
      justificativa: 'Falta de troco',
    });
  });

  it('propaga o código estável do erro da API', async () => {
    const c = clienteCaixa('l', 'tok', '', f({ codigo: 'TERMINAL_COM_TURNO_ABERTO', mensagem: 'x' }, 409));
    await expect(c.abrirTurno({ chaveOperacao: 'a', terminal: 'P', fundoInicial: 0 })).rejects.toMatchObject({
      status: 409,
      codigo: 'TERMINAL_COM_TURNO_ABERTO',
    });
  });
});

describe('clienteVendas', () => {
  it('consulta a venda pelo número', async () => {
    let url = '';
    const f = (async (u: string) => {
      url = u;
      return new Response('[]', { status: 200 });
    }) as unknown as typeof fetch;
    await clienteVendas('l', 'tok', '', f).vendas({ numero: 7 });
    expect(url).toBe('/api/v1/lojas/l/vendas?numero=7');
  });

  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('finaliza a venda com a chave de operação, o turno e o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteVendas('loja 1', 'tok', 'http://api', f({ id: 'v1', numero: 1 }));
    await c.finalizar({
      chaveOperacao: 'v-1',
      turnoId: 't1',
      itens: [{ produtoId: 'p1', quantidade: 2, precoEsperado: 10 }],
      pagamentos: [{ meio: 'PIX', valor: 20, referenciaExterna: 'TX-1' }],
    });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/vendas');
    expect(chamadas[0]?.init?.method).toBe('POST');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[0]?.init?.body)).chaveOperacao).toBe('v-1');
  });

  it('localiza a venda pela referência do pagamento e devolve null quando nada foi registrado', async () => {
    chamadas.length = 0;
    const achou = await clienteVendas('l', 'tok', '', f([{ id: 'v1' }])).localizarPorReferencia('E2E 1');
    expect(achou).toEqual({ id: 'v1' });
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/vendas?referenciaPagamento=E2E+1');
    expect(await clienteVendas('l', 'tok', '', f([])).localizarPorReferencia('X')).toBeNull();
  });

  it('propaga o erro de estoque insuficiente com o código da API', async () => {
    const c = clienteVendas('l', 'tok', '', f({ codigo: 'ESTOQUE_INSUFICIENTE', mensagem: 'Estoque insuficiente' }, 409));
    await expect(c.venda('v1')).rejects.toBeInstanceOf(ErroApi);
  });
});

describe('clienteDevolucoes', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('devolve itens com motivo, destino e restituição, com o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteDevolucoes('loja 1', 'tok', 'http://api', f({ id: 'd1' }, 201));
    await c.devolver('v 1', {
      chaveOperacao: 'd-1',
      turnoId: 't1',
      motivo: 'Cliente desistiu',
      itens: [{ vendaItemId: 'i1', quantidade: 1, destino: 'REVENDA' }],
      restituicoes: [{ meio: 'DINHEIRO', valor: 10 }],
    });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/vendas/v%201/devolucoes');
    expect(chamadas[0]?.init?.method).toBe('POST');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[0]?.init?.body)).itens[0].destino).toBe('REVENDA');
  });

  it('cancela a venda e consulta a elegibilidade', async () => {
    chamadas.length = 0;
    const c = clienteDevolucoes('l', 'tok', '', f({}));
    await c.cancelar('v1', { chaveOperacao: 'c-1', turnoId: 't1', motivo: 'Erro', restituicoes: [] });
    await c.elegibilidadeDevolucao('v1');
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/vendas/v1/cancelamento');
    expect(chamadas[1]?.url).toBe('/api/v1/lojas/l/vendas/v1/elegibilidade-devolucao');
    expect(chamadas[1]?.init?.method).toBe('GET');
  });

  it('propaga a recusa de devolução acima do elegível com o código da API', async () => {
    const c = clienteDevolucoes('l', 'tok', '', f({ codigo: 'DEVOLUCAO_ACIMA_DO_ELEGIVEL', mensagem: 'Acima' }, 409));
    const erro = await c.devolver('v1', { chaveOperacao: 'd', turnoId: 't', motivo: 'xxx', itens: [], restituicoes: [] }).catch((e) => e);
    expect(erro).toBeInstanceOf(ErroApi);
    expect((erro as ErroApi).codigo).toBe('DEVOLUCAO_ACIMA_DO_ELEGIVEL');
  });
});

describe('clienteRelatorios', () => {
  it('consulta por período com token e devolve o CSV como Blob', async () => {
    const urls: string[] = [];
    const f = (async (url: string, init?: RequestInit) => {
      urls.push(url);
      expect((init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
      return url.includes('/csv')
        ? new Response('dia;vendas\r\n', { status: 200, headers: { 'Content-Type': 'text/csv' } })
        : new Response(JSON.stringify({ totais: { liquido: 78 } }), { status: 200 });
    }) as unknown as typeof fetch;
    const c = clienteRelatorios('loja 1', 'tok', 'http://api', f);
    expect((await c.vendas('2026-12-01', '2026-12-12')).totais.liquido).toBe(78);
    const arquivo = await c.csvVendas('2026-12-01', '2026-12-12', 'MEIO');
    expect(await arquivo.text()).toBe('dia;vendas\r\n');
    await c.estoque({ q: 'arroz', incluirInativos: true });
    await c.estoque();
    expect(urls).toEqual([
      'http://api/api/v1/lojas/loja%201/relatorios/vendas?de=2026-12-01&ate=2026-12-12',
      'http://api/api/v1/lojas/loja%201/relatorios/vendas/csv?de=2026-12-01&ate=2026-12-12&visao=MEIO',
      'http://api/api/v1/lojas/loja%201/relatorios/estoque?q=arroz&incluirInativos=true',
      'http://api/api/v1/lojas/loja%201/relatorios/estoque',
    ]);
  });

  it('propaga o erro de período com o código da API, também na exportação', async () => {
    const f = (async () =>
      new Response(JSON.stringify({ codigo: 'PERIODO_MUITO_LONGO', mensagem: 'Longo' }), { status: 400 })) as unknown as typeof fetch;
    const c = clienteRelatorios('l', 'tok', '', f);
    for (const erro of [await c.vendas('a', 'b').catch((e) => e), await c.csvFechamentos('a', 'b').catch((e) => e)]) {
      expect(erro).toBeInstanceOf(ErroApi);
      expect((erro as ErroApi).codigo).toBe('PERIODO_MUITO_LONGO');
    }
  });
});

describe('clienteVendas com aprovação de desconto', () => {
  it('envia as credenciais do gerente presente apenas no corpo da venda', async () => {
    let corpo = '';
    const f = (async (_url: string, init?: RequestInit) => {
      corpo = String(init?.body);
      return new Response(JSON.stringify({ id: 'v1' }), { status: 201 });
    }) as unknown as typeof fetch;
    await clienteVendas('l', 'tok', '', f).finalizar({
      chaveOperacao: 'd-1',
      turnoId: 't1',
      itens: [{ produtoId: 'p1', quantidade: 1, desconto: 2 }],
      pagamentos: [{ meio: 'DINHEIRO', valor: 10 }],
      aprovacaoDesconto: { email: 'gerente@teste.local', senha: 'x' },
    });
    expect(JSON.parse(corpo).aprovacaoDesconto.email).toBe('gerente@teste.local');
  });
});

describe('clienteFiscal', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('emite, consulta e cancela pelas rotas da venda, com o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteFiscal('loja 1', 'tok', 'http://api', f({ situacao: 'AUTORIZADO' }));
    expect((await c.emitir('v 1')).situacao).toBe('AUTORIZADO');
    await c.consultar('v1');
    await c.cancelar('v1', 'Venda cancelada');
    await c.documento('v1');
    expect(chamadas.map((x) => x.url)).toEqual([
      'http://api/api/v1/lojas/loja%201/vendas/v%201/fiscal/emissao',
      'http://api/api/v1/lojas/loja%201/vendas/v1/fiscal/consulta',
      'http://api/api/v1/lojas/loja%201/vendas/v1/fiscal/cancelamento',
      'http://api/api/v1/lojas/loja%201/vendas/v1/fiscal',
    ]);
    expect(chamadas[2]?.init?.body).toBe(JSON.stringify({ motivo: 'Venda cancelada' }));
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
  });

  it('expõe o código de erro da API', async () => {
    const c = clienteFiscal('l', 'tok', '', f({ codigo: 'RETORNO_INCERTO', mensagem: 'Consulte de novo' }, 409));
    await expect(c.emitir('v1')).rejects.toMatchObject({ codigo: 'RETORNO_INCERTO' });
  });
});

describe('clienteMigracao', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('simula e importa a planilha com a chave da carga e o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteMigracao('loja 1', 'tok', 'http://api', f({ totalLinhas: 1, linhas: [] }));
    await c.simular({ csv: 'sku;descricao\nA;B', mapeamento: { sku: 'ref' } });
    await c.importar({ chaveCarga: 'carga-1', csv: 'x', arquivoNome: 'inicial.csv' });
    expect(chamadas.map((x) => x.url)).toEqual([
      'http://api/api/v1/lojas/loja%201/migracao/cargas/simulacao',
      'http://api/api/v1/lojas/loja%201/migracao/cargas',
    ]);
    expect((chamadas[1]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[1]?.init?.body)).chaveCarga).toBe('carga-1');
  });

  it('consulta cargas e traduz erro em ErroApi', async () => {
    chamadas.length = 0;
    await clienteMigracao('l', 't', '', f([])).carga('c/1');
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/migracao/cargas/c%2F1');
    const c = clienteMigracao('l', 't', '', f({ codigo: 'CHAVE_OPERACAO_REUTILIZADA', mensagem: 'x' }, 409));
    await expect(c.importar({ chaveCarga: 'k', csv: 'x' })).rejects.toMatchObject({ status: 409 });
  });
});

describe('clienteSaldosAbertura', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('simula e importa com data de corte, origem, chave da carga e token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteSaldosAbertura('loja 1', 'tok', 'http://api', f({ totalLinhas: 1, linhas: [] }));
    await c.simular({ dataCorte: '2026-12-12', csv: 'tipo;saldo', totalControleReceber: 230 });
    await c.importar({ chaveCarga: 'mig-1', origemDados: 'Caderneta anterior', dataCorte: '2026-12-12', csv: 'x' });
    expect(chamadas.map((x) => x.url)).toEqual([
      'http://api/api/v1/lojas/loja%201/migracao/saldos-abertura/simulacao',
      'http://api/api/v1/lojas/loja%201/migracao/saldos-abertura',
    ]);
    expect((chamadas[1]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[0]?.init?.body)).totalControleReceber).toBe(230);
    expect(JSON.parse(String(chamadas[1]?.init?.body)).chaveCarga).toBe('mig-1');
  });

  it('consulta cargas e segregados e traduz o total de controle divergente em ErroApi', async () => {
    chamadas.length = 0;
    const c = clienteSaldosAbertura('l', 't', '', f([]));
    await c.carga('c/1');
    await c.segregados();
    expect(chamadas.map((x) => x.url)).toEqual([
      '/api/v1/lojas/l/migracao/saldos-abertura/c%2F1',
      '/api/v1/lojas/l/migracao/saldos-abertura/segregados',
    ]);
    const e = clienteSaldosAbertura('l', 't', '', f({ codigo: 'TOTAL_CONTROLE_DIVERGE', mensagem: 'x' }, 422));
    await expect(e.importar({ chaveCarga: 'k', origemDados: 'Sistema', dataCorte: '2026-12-12', csv: 'x' })).rejects.toMatchObject({ status: 422 });
  });
});

describe('clienteConfiguracao', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('grava a política com a versão lida, método PUT e token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteConfiguracao('loja 1', 'tok', 'http://api', f({ versao: 2 }));
    await c.gravarPolitica({
      versao: 1,
      descontoLimitePercentual: 10,
      sangriaLimite: 300,
      estornoLimite: null,
      ajusteLimite: 50,
      fiadoPrazoDias: 30,
      exigirTerminalCadastrado: false,
    });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/configuracao/politica');
    expect(chamadas[0]?.init?.method).toBe('PUT');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[0]?.init?.body))).toMatchObject({ versao: 1, estornoLimite: null, fiadoPrazoDias: 30 });
  });

  it('chama meios, terminais e consulta nas rotas certas', async () => {
    chamadas.length = 0;
    const c = clienteConfiguracao('l', 't', '', f({}));
    await c.obter();
    await c.definirMeioPagamento('PIX', false);
    await c.criarTerminal('PDV-1', 'Caixa 1');
    await c.atualizarTerminal('a/b', 'Caixa 1', false);
    await c.renomearLoja('Mercadinho');
    expect(chamadas.map((x) => `${x.init?.method ?? 'GET'} ${x.url}`)).toEqual([
      'GET /api/v1/lojas/l/configuracao',
      'PUT /api/v1/lojas/l/configuracao/meios-pagamento/PIX',
      'POST /api/v1/lojas/l/configuracao/terminais',
      'PUT /api/v1/lojas/l/configuracao/terminais/a%2Fb',
      'PUT /api/v1/lojas/l/configuracao/loja',
    ]);
  });

  it('traduz versão desatualizada em ErroApi', async () => {
    const c = clienteConfiguracao('l', 't', '', f({ codigo: 'VERSAO_DESATUALIZADA', mensagem: 'x' }, 409));
    await expect(c.renomearLoja('X')).rejects.toMatchObject({ status: 409 });
  });
});

describe('clienteCompras', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('cobre pedidos, aprovação, cancelamento e fornecedores com ids codificados', async () => {
    chamadas.length = 0;
    const c = clienteCompras('l', 'tok', '', f({ id: 'x' }));
    await c.pedidos({ status: 'PARCIAL', fornecedorId: 'f 1', limite: 10 });
    await c.pedido('p/1');
    await c.criarPedido({ fornecedorId: 'f', itens: [{ produtoId: 'p', quantidade: 2, custoUnitario: 3 }] });
    await c.atualizarPedido('p/1', { fornecedorId: 'f', itens: [] });
    await c.aprovarPedido('p/1');
    await c.cancelarPedido('p/1', 'sem estoque');
    await c.fornecedores('alfa beta');
    await c.atualizarFornecedor('f/1', { nome: 'Alfa', ativo: false });
    expect(chamadas.map((x) => `${x.init?.method} ${x.url}`)).toEqual([
      'GET /api/v1/lojas/l/compras/pedidos?status=PARCIAL&fornecedorId=f+1&limite=10',
      'GET /api/v1/lojas/l/compras/pedidos/p%2F1',
      'POST /api/v1/lojas/l/compras/pedidos',
      'PUT /api/v1/lojas/l/compras/pedidos/p%2F1',
      'POST /api/v1/lojas/l/compras/pedidos/p%2F1/aprovar',
      'POST /api/v1/lojas/l/compras/pedidos/p%2F1/cancelar',
      'GET /api/v1/lojas/l/fornecedores?q=alfa+beta',
      'PUT /api/v1/lojas/l/fornecedores/f%2F1',
    ]);
    expect(JSON.parse(String(chamadas[5]?.init?.body))).toEqual({ motivo: 'sem estoque' });
  });

  it('envia a entrega com a chave de operação e propaga a exigência de justificativa', async () => {
    chamadas.length = 0;
    const c = clienteCompras(
      'l',
      'tok',
      '',
      f({ codigo: 'JUSTIFICATIVA_OBRIGATORIA', mensagem: 'Divergência exige justificativa' }, 422),
    );
    await expect(
      c.receber('p 1', { chaveOperacao: 'e-1', itens: [{ pedidoItemId: 'i', quantidade: 12, custoUnitario: 4 }] }),
    ).rejects.toMatchObject({ codigo: 'JUSTIFICATIVA_OBRIGATORIA' });
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/compras/pedidos/p%201/recebimentos');
    expect(JSON.parse(String(chamadas[0]?.init?.body)).chaveOperacao).toBe('e-1');
  });
});

describe('clienteFinanceiro', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('cobre obrigações, baixas, estorno e fluxo com ids codificados', async () => {
    chamadas.length = 0;
    const c = clienteFinanceiro('l', 'tok', '', f({ id: 'x' }));
    await c.contas({ situacao: 'PARCIAL', origem: 'COMPRA', vencimentoDe: '2026-01-01', limite: 10 });
    await c.conta('c/1');
    await c.gerarDeCompra({ pedidoId: 'p', chaveOperacao: 'k1', parcelas: [{ vencimento: '2026-02-01', valor: 10 }] });
    await c.gerarDespesa({ chaveOperacao: 'k2', descricao: 'Aluguel', parcelas: [{ vencimento: '2026-02-01', valor: 10 }] });
    await c.pagar('c/1', 'p 1', { chaveOperacao: 'k3', valor: 5, meio: 'PIX' });
    await c.estornar('c/1', 'b/1', { chaveOperacao: 'k4', motivo: 'duplicado' });
    await c.fluxoCaixa({ de: '2026-01-01', ate: '2026-01-31' });
    await c.fluxoCaixa();
    expect(chamadas.map((x) => `${x.init?.method} ${x.url}`)).toEqual([
      'GET /api/v1/lojas/l/financeiro/contas-pagar?situacao=PARCIAL&origem=COMPRA&vencimentoDe=2026-01-01&limite=10',
      'GET /api/v1/lojas/l/financeiro/contas-pagar/c%2F1',
      'POST /api/v1/lojas/l/financeiro/contas-pagar/compras',
      'POST /api/v1/lojas/l/financeiro/contas-pagar/despesas',
      'POST /api/v1/lojas/l/financeiro/contas-pagar/c%2F1/parcelas/p%201/baixas',
      'POST /api/v1/lojas/l/financeiro/contas-pagar/c%2F1/baixas/b%2F1/estornos',
      'GET /api/v1/lojas/l/financeiro/fluxo-caixa?de=2026-01-01&ate=2026-01-31',
      'GET /api/v1/lojas/l/financeiro/fluxo-caixa',
    ]);
    expect(JSON.parse(String(chamadas[4]?.init?.body))).toEqual({ chaveOperacao: 'k3', valor: 5, meio: 'PIX' });
  });

  it('propaga o erro de valor acima do saldo', async () => {
    const c = clienteFinanceiro('l', 'tok', '', f({ codigo: 'VALOR_ACIMA_DO_SALDO', mensagem: 'Acima do saldo' }, 422));
    await expect(c.pagar('c', 'p', { chaveOperacao: 'k', valor: 999, meio: 'PIX' })).rejects.toMatchObject({
      codigo: 'VALOR_ACIMA_DO_SALDO',
      status: 422,
    });
  });
});

describe('clienteContasReceber', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('cobre títulos, fiado, recebimento, estorno, divergência, agenda e projeção com ids codificados', async () => {
    chamadas.length = 0;
    const c = clienteContasReceber('l', 'tok', '', f({ id: 'x' }));
    await c.contas({ situacao: 'ABERTA', origem: 'FIADO', clienteId: 'cli 1', limite: 10 });
    await c.conta('c/1');
    await c.comprovante('c/1', 'b/1');
    await c.gerarDePagamento({
      pagamentoId: 'pg',
      chaveOperacao: 'k1',
      intermediario: 'Adq X',
      parcelas: [{ vencimento: '2026-12-30', valorBruto: 100, taxa: 3 }],
    });
    await c.gerarFiado({ vendaId: 'v', clienteId: 'cli', chaveOperacao: 'k2', valor: 50, prazoDias: 15 });
    await c.receber('c/1', 'p 1', { chaveOperacao: 'k3', valor: 40, meio: 'DINHEIRO', turnoId: 't1' });
    await c.estornar('c/1', 'b/1', { chaveOperacao: 'k4', motivo: 'engano', turnoId: 't1' });
    await c.registrarDivergencia('c/1', 'p 1', { chaveOperacao: 'k5', valorRecebido: 90, motivo: 'chargeback' });
    await c.resolverDivergencia('c/1', 'd/1', 'contestado');
    await c.faixasDeAtraso({ origem: 'CARTAO' });
    await c.fiadoDoCliente('cli 1');
    await c.projecaoCaixa({ de: '2026-12-01', ate: '2026-12-31' });
    expect(chamadas.map((x) => `${x.init?.method} ${x.url}`)).toEqual([
      'GET /api/v1/lojas/l/financeiro/contas-receber?situacao=ABERTA&origem=FIADO&clienteId=cli+1&limite=10',
      'GET /api/v1/lojas/l/financeiro/contas-receber/c%2F1',
      'GET /api/v1/lojas/l/financeiro/contas-receber/c%2F1/baixas/b%2F1/comprovante',
      'POST /api/v1/lojas/l/financeiro/contas-receber/pagamentos',
      'POST /api/v1/lojas/l/financeiro/contas-receber/fiado',
      'POST /api/v1/lojas/l/financeiro/contas-receber/c%2F1/parcelas/p%201/baixas',
      'POST /api/v1/lojas/l/financeiro/contas-receber/c%2F1/baixas/b%2F1/estornos',
      'POST /api/v1/lojas/l/financeiro/contas-receber/c%2F1/parcelas/p%201/divergencias',
      'POST /api/v1/lojas/l/financeiro/contas-receber/c%2F1/divergencias/d%2F1/resolucao',
      'GET /api/v1/lojas/l/financeiro/contas-receber/faixas-atraso?origem=CARTAO',
      'GET /api/v1/lojas/l/financeiro/fiado/clientes/cli%201',
      'GET /api/v1/lojas/l/financeiro/projecao-caixa?de=2026-12-01&ate=2026-12-31',
    ]);
    expect(JSON.parse(String(chamadas[5]?.init?.body))).toEqual({
      chaveOperacao: 'k3',
      valor: 40,
      meio: 'DINHEIRO',
      turnoId: 't1',
    });
    expect(JSON.parse(String(chamadas[8]?.init?.body))).toEqual({ resolucao: 'contestado' });
  });

  it('propaga o bloqueio do fiado e o excesso sobre o saldo', async () => {
    const bloqueado = clienteContasReceber('l', 'tok', '', f({ codigo: 'CLIENTE_BLOQUEADO_FIADO', mensagem: 'Em aberto' }, 409));
    await expect(
      bloqueado.gerarFiado({ vendaId: 'v', clienteId: 'c', chaveOperacao: 'k', valor: 10 }),
    ).rejects.toMatchObject({ codigo: 'CLIENTE_BLOQUEADO_FIADO', status: 409 });
    const acima = clienteContasReceber('l', 'tok', '', f({ codigo: 'VALOR_ACIMA_DO_SALDO', mensagem: 'Acima' }, 422));
    await expect(acima.receber('c', 'p', { chaveOperacao: 'k', valor: 999, meio: 'TRANSFERENCIA' })).rejects.toMatchObject({
      codigo: 'VALOR_ACIMA_DO_SALDO',
      status: 422,
    });
  });
});

describe('clienteConciliacao', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('importa, consulta, reprocessa e resolve pelas rotas da loja, com o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteConciliacao('loja 1', 'tok', 'http://api', f({ repetido: true }));
    expect((await c.importar('Adq X', 'tipo;meio', 'extrato.csv')).repetido).toBe(true);
    await c.transacoes({ status: 'PENDENTE', meio: 'PIX', de: '2026-12-01' });
    await c.resumo('2026-12-01', '2026-12-31');
    await c.reprocessar();
    await c.resolver('t 1', 'ACEITAR_DIVERGENCIA', 'Gorjeta');
    expect(chamadas.map((x) => x.url)).toEqual([
      'http://api/api/v1/lojas/loja%201/conciliacao/arquivos',
      'http://api/api/v1/lojas/loja%201/conciliacao/transacoes?de=2026-12-01&status=PENDENTE&meio=PIX',
      'http://api/api/v1/lojas/loja%201/conciliacao/resumo?de=2026-12-01&ate=2026-12-31',
      'http://api/api/v1/lojas/loja%201/conciliacao/reprocessamento',
      'http://api/api/v1/lojas/loja%201/conciliacao/transacoes/t%201/resolucao',
    ]);
    expect(chamadas[0]?.init?.body).toBe(JSON.stringify({ adquirente: 'Adq X', csv: 'tipo;meio', nomeArquivo: 'extrato.csv' }));
    expect(chamadas[4]?.init?.body).toBe(JSON.stringify({ acao: 'ACEITAR_DIVERGENCIA', motivo: 'Gorjeta' }));
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
  });

  it('pede à API só as transações da venda informada', async () => {
    chamadas.length = 0;
    await clienteConciliacao('l', 'tok', '', f([])).transacoes({ status: 'CONCILIADA', vendaId: 'v1' });
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/conciliacao/transacoes?status=CONCILIADA&vendaId=v1');
  });

  it('expõe o código de erro da API', async () => {
    const c = clienteConciliacao('l', 'tok', '', f({ codigo: 'ARQUIVO_INVALIDO', mensagem: 'linha 2' }, 400));
    await expect(c.importar('Adq X', 'x')).rejects.toMatchObject({ codigo: 'ARQUIVO_INVALIDO' });
  });
});

describe('clienteContingencia (PDV-04)', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('consulta a situação do terminal com o token Bearer e o terminal codificado', async () => {
    chamadas.length = 0;
    const situacao = { versao: 2, terminal: 'PDV 1', permitida: true };
    const r = await clienteContingencia('loja 1', 'tok', 'http://api', f(situacao)).situacao('PDV 1');
    expect(r).toEqual(situacao);
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/contingencia?terminal=PDV%201');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
  });

  it('grava a política com a versão que o cliente viu e propaga VERSAO_DESATUALIZADA', async () => {
    chamadas.length = 0;
    const c = clienteContingencia('l', 'tok', '', f({ versao: 3 }));
    await c.gravarPolitica({ versao: 2, vendaAvulsa: true, cartaoPix: false, terminais: ['PDV-1'] });
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/contingencia/politica');
    expect(chamadas[0]?.init?.method).toBe('PUT');
    expect(JSON.parse(String(chamadas[0]?.init?.body))).toEqual({ versao: 2, vendaAvulsa: true, cartaoPix: false, terminais: ['PDV-1'] });
    const conflito = clienteContingencia('l', 'tok', '', f({ codigo: 'VERSAO_DESATUALIZADA', mensagem: 'x' }, 409));
    await expect(conflito.gravarPolitica({ versao: 1, vendaAvulsa: false, cartaoPix: false, terminais: [] })).rejects.toMatchObject({ status: 409, codigo: 'VERSAO_DESATUALIZADA' });
  });

  it('a venda de contingência leva o horário do terminal no corpo', async () => {
    chamadas.length = 0;
    await clienteVendas('l', 'tok', '', f({ id: 'v1' })).finalizar({
      chaveOperacao: 'k',
      turnoId: 't',
      itens: [{ produtoId: 'p', quantidade: 1 }],
      pagamentos: [{ meio: 'DINHEIRO', valor: 10 }],
      contingencia: { realizadaEm: '2026-12-12T10:00:00.000Z' },
    });
    expect(JSON.parse(String(chamadas[0]?.init?.body)).contingencia).toEqual({ realizadaEm: '2026-12-12T10:00:00.000Z' });
  });
});

describe('clienteClientes', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('cadastra, busca e consulta o saldo de fiado com o token Bearer', async () => {
    chamadas.length = 0;
    const c = clienteClientes('loja 1', 'tok', 'http://api', f({ id: 'c1' }));
    await c.cadastrar({ nome: 'Maria da Silva', documento: '529.982.247-25' });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/clientes');
    expect(chamadas[0]?.init?.method).toBe('POST');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    await c.buscar('maria', { limite: 10 });
    expect(chamadas[1]?.url).toBe('http://api/api/v1/lojas/loja%201/clientes?q=maria&limite=10');
    await c.fiado('c 1');
    expect(chamadas[2]?.url).toBe('http://api/api/v1/lojas/loja%201/clientes/c%201/fiado');
    await c.historico('c1');
    expect(chamadas[3]?.url).toBe('http://api/api/v1/lojas/loja%201/clientes/c1/historico');
    await c.porDocumento('529.982.247-25');
    expect(chamadas[4]?.url).toBe('http://api/api/v1/lojas/loja%201/clientes/documento/529.982.247-25');
    await c.alterar('c1', { ativo: false });
    expect(chamadas[5]?.init?.method).toBe('PUT');
  });

  it('propaga o cadastro duplicado com o código da API', async () => {
    const c = clienteClientes('l', 'tok', '', f({ codigo: 'CLIENTE_DUPLICADO', mensagem: 'Já existe' }, 409));
    await expect(c.cadastrar({ nome: 'Maria da Silva', documento: '52998224725' })).rejects.toBeInstanceOf(ErroApi);
  });

  it('busca a página seguinte com deslocamento', async () => {
    chamadas.length = 0;
    const c = clienteClientes('l1', 'tok', 'http://api', f([]));
    await c.buscar('', { incluirInativos: true, limite: 51, deslocamento: 100 });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/l1/clientes?incluirInativos=true&limite=51&deslocamento=100');
  });
});

describe('clienteFechamento', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('usa as rotas do fechamento com o token Bearer e o corpo em JSON', async () => {
    chamadas.length = 0;
    const c = clienteFechamento('loja 1', 'tok', 'http://api', f({}));
    await c.definirCriterioCusto('CUSTO_MEDIO');
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/financeiro/politica-custo');
    expect(chamadas[0]?.init?.method).toBe('PUT');
    expect(chamadas[0]?.init?.body).toBe('{"criterioCusto":"CUSTO_MEDIO"}');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    await c.apurar('2026-11-01', '2026-11-30');
    expect(chamadas[1]?.url).toBe('http://api/api/v1/lojas/loja%201/financeiro/apuracao?de=2026-11-01&ate=2026-11-30');
    await c.fechar({ de: '2026-11-01', ate: '2026-11-30', chaveOperacao: 'k1', justificativa: 'Período conferido' });
    expect(chamadas[2]?.url).toBe('http://api/api/v1/lojas/loja%201/financeiro/fechamentos');
    expect(chamadas[2]?.init?.method).toBe('POST');
    await c.fechamentos({ limite: 10 });
    expect(chamadas[3]?.url).toBe('http://api/api/v1/lojas/loja%201/financeiro/fechamentos?limite=10');
    await c.reabrir('f 1', { chaveOperacao: 'k2', justificativa: 'Corrigir o pagamento' });
    expect(chamadas[4]?.url).toBe('http://api/api/v1/lojas/loja%201/financeiro/fechamentos/f%201/reabertura');
    await c.ajustar('f1', { chaveOperacao: 'k3', classe: 'RECEITA', valor: 5, descricao: 'Ajuste', justificativa: 'Conferência posterior' });
    expect(chamadas[5]?.url).toBe('http://api/api/v1/lojas/loja%201/financeiro/fechamentos/f1/ajustes');
    await c.classificarDespesa('aluguel', 'OPERACIONAL');
    expect(chamadas[6]?.init?.body).toBe('{"categoria":"aluguel","classe":"OPERACIONAL"}');
  });

  it('propaga a recusa por período fechado com o código da API', async () => {
    const c = clienteFechamento('l', 'tok', '', f({ codigo: 'FECHAMENTO_COM_PENDENCIAS', mensagem: 'Há pendências' }, 422));
    await expect(c.fechar({ de: '2026-11-01', ate: '2026-11-30', chaveOperacao: 'k', justificativa: 'Período conferido' }))
      .rejects.toBeInstanceOf(ErroApi);
  });
});

describe('clienteDocumentosCompra', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('cobre documento, conferência, obrigação, devolução e créditos com ids codificados', async () => {
    chamadas.length = 0;
    const c = clienteDocumentosCompra('l', 'tok', '', f({ id: 'x' }));
    await c.documentos({ status: 'CONFERIDO', fornecedorId: 'f 1', comDivergencia: true });
    await c.documento('d/1');
    await c.registrarDocumento({
      fornecedorId: 'f',
      numero: '123',
      emissao: '2026-12-01',
      valorTotal: 10,
      itens: [{ produtoId: 'p', quantidade: 2, custoUnitario: 5 }],
    });
    await c.conferir('d/1', { itens: [{ documentoItemId: 'i', quantidadeEntregue: 2 }] });
    await c.gerarObrigacao('d/1', [{ vencimento: '2027-01-10', valor: 10 }]);
    await c.devolucoes({ documentoId: 'd/1' });
    await c.devolucao('v/1');
    await c.devolverAoFornecedor({
      chaveOperacao: 'k1',
      documentoId: 'd',
      motivo: 'DEFEITO',
      itens: [{ documentoItemId: 'i', quantidade: 1 }],
    });
    await c.creditos('f/1');
    expect(chamadas.map((x) => `${x.init?.method} ${x.url}`)).toEqual([
      'GET /api/v1/lojas/l/compras/documentos?status=CONFERIDO&fornecedorId=f+1&comDivergencia=true',
      'GET /api/v1/lojas/l/compras/documentos/d%2F1',
      'POST /api/v1/lojas/l/compras/documentos',
      'POST /api/v1/lojas/l/compras/documentos/d%2F1/conferencia',
      'POST /api/v1/lojas/l/compras/documentos/d%2F1/obrigacao',
      'GET /api/v1/lojas/l/compras/devolucoes?documentoId=d%2F1',
      'GET /api/v1/lojas/l/compras/devolucoes/v%2F1',
      'POST /api/v1/lojas/l/compras/devolucoes',
      'GET /api/v1/lojas/l/fornecedores/f%2F1/creditos',
    ]);
    expect(JSON.parse(String(chamadas[7]?.init?.body)).chaveOperacao).toBe('k1');
  });

  it('propaga a recusa de devolução acima do entregue', async () => {
    const c = clienteDocumentosCompra(
      'l',
      'tok',
      '',
      f({ codigo: 'QUANTIDADE_ACIMA_DO_RECEBIDO', mensagem: 'acima' }, 422),
    );
    await expect(
      c.devolverAoFornecedor({ chaveOperacao: 'k', documentoId: 'd', motivo: 'EXCESSO', itens: [] }),
    ).rejects.toMatchObject({ codigo: 'QUANTIDADE_ACIMA_DO_RECEBIDO' });
  });
});

describe('clienteMaquininha', () => {
  const chamadas: { url: string; init?: RequestInit }[] = [];
  const f = (corpo: unknown, status = 200) =>
    (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, init });
      return new Response(JSON.stringify(corpo), { status });
    }) as unknown as typeof fetch;

  it('cobra com a chave de operação, o turno e o token Bearer', async () => {
    chamadas.length = 0;
    await clienteMaquininha('loja 1', 'tok', 'http://api', f({ id: 't1', status: 'APROVADA' })).cobrar({
      chaveOperacao: 'c-1',
      turnoId: 'turno',
      meio: 'CARTAO_CREDITO',
      valor: 10,
      parcelas: 2,
    });
    expect(chamadas[0]?.url).toBe('http://api/api/v1/lojas/loja%201/maquininha/transacoes');
    expect(chamadas[0]?.init?.method).toBe('POST');
    expect((chamadas[0]?.init?.headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(String(chamadas[0]?.init?.body))).toMatchObject({ chaveOperacao: 'c-1', valor: 10, parcelas: 2 });
  });

  it('consulta, cancela, estorna e resolve pela transação original', async () => {
    chamadas.length = 0;
    const c = clienteMaquininha('l', 'tok', '', f({}));
    await c.consultar('a/b');
    await c.cancelar('t1', 'cliente desistiu');
    await c.estornar('t1', { chaveOperacao: 'e-1', valor: 4, motivo: 'devolução parcial' });
    await c.resolverManualmente('t1', { acao: 'NAO_COBRADA', motivo: 'terminal sem rede' });
    expect(chamadas.map((x) => x.url)).toEqual([
      '/api/v1/lojas/l/maquininha/transacoes/a%2Fb/consulta',
      '/api/v1/lojas/l/maquininha/transacoes/t1/cancelamento',
      '/api/v1/lojas/l/maquininha/transacoes/t1/estorno',
      '/api/v1/lojas/l/maquininha/transacoes/t1/resolucao-manual',
    ]);
    expect(chamadas.every((x) => x.init?.method === 'POST')).toBe(true);
  });

  it('lista as pendências em aberto para a conciliação', async () => {
    chamadas.length = 0;
    await clienteMaquininha('l', 'tok', '', f([])).transacoes({ apenasEmAberto: true, turnoId: 't' });
    expect(chamadas[0]?.url).toBe('/api/v1/lojas/l/maquininha/transacoes?turnoId=t&apenasEmAberto=true');
  });
});
