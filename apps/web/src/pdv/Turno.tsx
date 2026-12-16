import { ErroApi, type ConciliacaoTurno, type FechamentoTurno, type NovaAberturaCaixa, type NovoFechamentoTurno, type TurnoCaixa } from '@mercadinho/contracts';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { centavosParaCampo, formatarMoeda, lerValorEmCentavos } from './dinheiro';
import { novaChaveOperacao } from './venda';

const reais = (valor: number): string => formatarMoeda(Math.round(valor * 100));
const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : e instanceof Error ? `${e.message} (sem confirmação: pode tentar de novo, a operação não é duplicada)` : 'Falha desconhecida');

/** Valor digitado, aceitando "0" (fundo zero), que `lerValorEmCentavos` recusa. */
const lerValorOuZero = (texto: string): number | null => (/^0+([.,]0{1,2})?$/.test(texto.trim()) ? 0 : lerValorEmCentavos(texto));

/**
 * Abertura de turno (CX-01) pelo PDV. A chave de operação nasce com os dados digitados e só muda quando eles mudam:
 * repetir o envio depois de uma queda de rede devolve o mesmo turno em vez de abrir outro.
 */
export function AbrirTurno({ abrir, terminalInicial, aoAbrir }: { abrir: (a: NovaAberturaCaixa) => Promise<TurnoCaixa>; terminalInicial: string; aoAbrir: (t: TurnoCaixa) => void }) {
  const [terminal, setTerminal] = useState(terminalInicial);
  const [fundo, setFundo] = useState('0,00');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const tentativa = useRef<{ assinatura: string; chave: string } | null>(null);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorOuZero(fundo);
    if (!terminal.trim()) return setErro('Informe o identificador do terminal.');
    if (centavos === null) return setErro('Fundo inicial inválido (ex.: 100,00).');
    const assinatura = `${terminal.trim()}|${centavos}`;
    if (tentativa.current?.assinatura !== assinatura) tentativa.current = { assinatura, chave: novaChaveOperacao() };
    setEnviando(true);
    setErro(null);
    try {
      aoAbrir(await abrir({ chaveOperacao: tentativa.current.chave, terminal: terminal.trim(), fundoInicial: centavos / 100 }));
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="entrada" onSubmit={(e) => void enviar(e)} aria-label="Abrir caixa">
      <h2>Abrir caixa</h2>
      <label>
        Terminal
        <input value={terminal} onChange={(e) => setTerminal(e.target.value)} autoComplete="off" />
      </label>
      <label>
        Fundo inicial (R$)
        <input value={fundo} onChange={(e) => setFundo(e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <button type="submit" disabled={enviando}>
        {enviando ? 'Abrindo…' : 'Abrir turno'}
      </button>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
    </form>
  );
}

export interface ServicoFechamento {
  conciliacao: (turnoId: string) => Promise<ConciliacaoTurno>;
  fecharTurno: (turnoId: string, f: NovoFechamentoTurno) => Promise<FechamentoTurno>;
}

/** Fechamento (CX-02): mostra o esperado calculado pela API, recebe o contado e a justificativa quando a API exige. */
export function FecharTurno({ turno, caixa, aoFechar, aoVoltar }: { turno: TurnoCaixa; caixa: ServicoFechamento; aoFechar: () => void; aoVoltar: () => void }) {
  const [conciliacao, setConciliacao] = useState<ConciliacaoTurno | null>(null);
  const [contado, setContado] = useState('');
  const [justificativa, setJustificativa] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const [fechado, setFechado] = useState<FechamentoTurno | null>(null);
  const tentativa = useRef<{ assinatura: string; chave: string } | null>(null);

  useEffect(() => {
    let ativo = true;
    caixa
      .conciliacao(turno.id)
      .then((c) => ativo && (setConciliacao(c), setContado(centavosParaCampo(Math.round(c.esperado * 100)))))
      .catch((e: unknown) => ativo && setErro(mensagem(e)));
    return () => {
      ativo = false;
    };
  }, [caixa, turno.id]);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorOuZero(contado);
    if (centavos === null) return setErro('Informe o valor contado no caixa (ex.: 350,00).');
    const assinatura = `${centavos}|${justificativa.trim()}`;
    if (tentativa.current?.assinatura !== assinatura) tentativa.current = { assinatura, chave: novaChaveOperacao() };
    setEnviando(true);
    setErro(null);
    try {
      setFechado(
        await caixa.fecharTurno(turno.id, {
          chaveOperacao: tentativa.current.chave,
          valorContado: centavos / 100,
          ...(justificativa.trim() ? { justificativa: justificativa.trim() } : {}),
        }),
      );
    } catch (falha) {
      setErro(falha instanceof ErroApi && falha.codigo === 'JUSTIFICATIVA_OBRIGATORIA' ? 'A diferença exige justificativa: preencha a justificativa da diferença.' : mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  if (fechado) {
    return (
      <section className="entrada" aria-label="Turno fechado">
        <h2>Turno fechado</h2>
        <p>
          Esperado {reais(fechado.esperado)} · Contado {reais(fechado.contado)} ·{' '}
          <strong data-testid="diferenca" className={fechado.diferenca === 0 ? 'diferenca diferenca--ok' : 'diferenca diferenca--alerta'}>Diferença {reais(fechado.diferenca)}</strong>
        </p>
        <p>
          Cartão débito {reais(fechado.totalCartaoDebito)} · crédito {reais(fechado.totalCartaoCredito)} · Pix {reais(fechado.totalPix)} (conferir com maquininha e extrato)
        </p>
        <button type="button" className="botao-primario" onClick={aoFechar}>
          Concluir
        </button>
      </section>
    );
  }

  return (
    <form className="entrada" onSubmit={(e) => void enviar(e)} aria-label="Fechar turno">
      <h2>Fechar turno · {turno.terminal}</h2>
      {conciliacao ? (
        <ul className="conferencia">
          <li>Fundo inicial: {reais(conciliacao.fundoInicial)}</li>
          <li>Vendas em dinheiro: {reais(conciliacao.totalVendas)}</li>
          <li>Suprimentos: {reais(conciliacao.totalSuprimentos)} · Sangrias: {reais(conciliacao.totalSangrias)}</li>
          <li>Devoluções: {reais(conciliacao.totalDevolucoes)}</li>
          <li>Recebimentos de fiado e títulos em dinheiro: {reais(conciliacao.totalRecebimentos)}</li>
          <li><strong>Dinheiro esperado: {reais(conciliacao.esperado)}</strong></li>
        </ul>
      ) : (
        !erro && <p>Calculando o esperado…</p>
      )}
      {conciliacao && conciliacao.sangriasPendentes > 0 && (
        <p role="alert" className="estado estado--alerta">⚠ Há sangria pendente de autorização: o turno não fecha até ser decidida.</p>
      )}
      <label>
        Valor contado no caixa (R$)
        <input value={contado} onChange={(e) => setContado(e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <label>
        Justificativa da diferença (se houver)
        <input value={justificativa} onChange={(e) => setJustificativa(e.target.value)} autoComplete="off" />
      </label>
      <button type="submit" disabled={enviando || !conciliacao}>
        {enviando ? 'Fechando…' : 'Fechar turno'}
      </button>
      <button type="button" onClick={aoVoltar} disabled={enviando}>
        Voltar ao PDV
      </button>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
    </form>
  );
}
