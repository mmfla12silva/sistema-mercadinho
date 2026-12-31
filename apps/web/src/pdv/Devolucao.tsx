import {
  ErroApi,
  type DestinoDevolucao,
  type DevolucaoRegistrada,
  type ElegibilidadeDevolucao,
  type MeioPagamento,
  type NovaDevolucao,
  type VendaRegistrada,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { centavosParaCampo, formatarMoeda, formatarQuantidade, lerQuantidade, lerValorEmCentavos, MILESIMOS, paraCentavos } from './dinheiro';
import { exigeReferencia, previaDevolucao, sugerirRestituicao } from './calculoDevolucao';
import { novaChaveOperacao } from './venda';

export interface ServicoDevolucaoPdv {
  /** Sem filtro, as vendas mais recentes; com `numero`, a venda da loja com aquele número. */
  vendas: (filtro?: { numero: number }) => Promise<VendaRegistrada[]>;
  elegibilidade: (vendaId: string) => Promise<ElegibilidadeDevolucao>;
  devolver: (vendaId: string, devolucao: NovaDevolucao) => Promise<DevolucaoRegistrada>;
}

const reais = (centavos: number) => formatarMoeda(centavos);
const MEIOS: Record<MeioPagamento, string> = { DINHEIRO: 'Dinheiro', PIX: 'Pix', CARTAO_DEBITO: 'Cartão de débito', CARTAO_CREDITO: 'Cartão de crédito' };
const SITUACAO: Record<ElegibilidadeDevolucao['situacao'], string> = {
  CONCLUIDA: 'Concluída',
  DEVOLVIDA_PARCIAL: 'Devolvida em parte',
  DEVOLVIDA: 'Devolvida',
  CANCELADA: 'Cancelada',
};
const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : e instanceof Error ? `${e.message} (sem confirmação: pode tentar de novo, a devolução não é duplicada)` : 'Falha desconhecida';

/**
 * Devolução de venda (PDV-03) para quem aprova estorno. Mostra o que ainda é elegível, a prévia do valor devolvido,
 * do abatimento do saldo de fiado e do excedente a restituir. A API continua sendo a autoridade: a chave de operação
 * só muda quando os dados mudam, então repetir o envio depois de uma queda de rede não duplica estoque, caixa nem
 * restituição.
 */
export function Devolucao({ servico, turnoId }: { servico: ServicoDevolucaoPdv; turnoId: string | null }) {
  const [vendas, setVendas] = useState<VendaRegistrada[] | null>(null);
  const [numero, setNumero] = useState('');
  // resultado da busca por número: `venda` nula quando a loja não tem venda com ele
  const [busca, setBusca] = useState<{ numero: number; venda: VendaRegistrada | null } | null>(null);
  const [buscando, setBuscando] = useState(false);
  const pedidoBusca = useRef(0);
  const [venda, setVenda] = useState<VendaRegistrada | null>(null);
  const [elegibilidade, setElegibilidade] = useState<ElegibilidadeDevolucao | null>(null);
  const [quantidades, setQuantidades] = useState<Record<string, string>>({});
  const [destinos, setDestinos] = useState<Record<string, DestinoDevolucao>>({});
  const [motivo, setMotivo] = useState('');
  const [manual, setManual] = useState<Record<string, string> | null>(null);
  const [referencias, setReferencias] = useState<Record<string, string>>({});
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const [registrada, setRegistrada] = useState<DevolucaoRegistrada | null>(null);
  const tentativa = useRef<{ assinatura: string; chave: string } | null>(null);

  const carregarLista = useCallback(() => {
    servico.vendas().then(setVendas, (e) => setErro(mensagem(e)));
  }, [servico]);
  useEffect(carregarLista, [carregarLista]);

  const visiveis = useMemo(() => {
    if (busca) return busca.venda ? [busca.venda] : [];
    const n = numero.trim();
    return (vendas ?? []).filter((v) => !n || String(v.numero).includes(n)).sort((a, b) => b.numero - a.numero);
  }, [vendas, numero, busca]);

  // mudar o número abandona a busca anterior, inclusive uma resposta que ainda esteja a caminho
  function digitarNumero(texto: string) {
    pedidoBusca.current += 1;
    setNumero(texto);
    setBusca(null);
    setBuscando(false);
  }

  async function buscar(e: FormEvent) {
    e.preventDefault();
    const texto = numero.trim();
    if (!texto) return;
    setErro(null);
    const n = Number(texto);
    if (!/^\d+$/.test(texto) || !Number.isSafeInteger(n)) return setErro('Digite só o número da venda.');
    const pedido = ++pedidoBusca.current;
    setBuscando(true);
    try {
      const achada = (await servico.vendas({ numero: n })).find((v) => v.numero === n) ?? null;
      if (pedido === pedidoBusca.current) setBusca({ numero: n, venda: achada });
    } catch (falha) {
      if (pedido === pedidoBusca.current) setErro(mensagem(falha));
    } finally {
      if (pedido === pedidoBusca.current) setBuscando(false);
    }
  }

  async function escolher(v: VendaRegistrada) {
    setErro(null);
    setRegistrada(null);
    try {
      const e = await servico.elegibilidade(v.id);
      setVenda(v);
      setElegibilidade(e);
      setQuantidades({});
      setDestinos({});
      setMotivo('');
      setManual(null);
      setReferencias({});
      tentativa.current = null;
    } catch (falha) {
      setErro(mensagem(falha));
    }
  }

  const leitura = useMemo(() => {
    const lidas = new Map<string, number>();
    const invalidas: string[] = [];
    if (elegibilidade) {
      for (const item of elegibilidade.itens) {
        const texto = (quantidades[item.vendaItemId] ?? '').trim();
        if (!texto || /^0+([.,]0+)?$/.test(texto)) continue;
        const q = lerQuantidade(texto, item.unidade);
        if (q === null || q > Math.round(item.quantidadeElegivel * MILESIMOS)) invalidas.push(item.descricao);
        else lidas.set(item.vendaItemId, q);
      }
    }
    return { lidas, invalidas };
  }, [elegibilidade, quantidades]);

  const previa = useMemo(() => (elegibilidade ? previaDevolucao(elegibilidade, leitura.lidas) : null), [elegibilidade, leitura.lidas]);
  const sugestao = useMemo(
    () => (elegibilidade && previa ? sugerirRestituicao(elegibilidade, previa.aRestituir) : new Map<MeioPagamento, number>()),
    [elegibilidade, previa],
  );

  const valorDoMeio = (meio: MeioPagamento): string => manual?.[meio] ?? (sugestao.has(meio) ? centavosParaCampo(sugestao.get(meio)!) : '');
  const editarMeio = (meio: MeioPagamento, texto: string) => {
    const base = manual ?? Object.fromEntries([...sugestao].map(([m, c]) => [m, centavosParaCampo(c)]));
    setManual({ ...base, [meio]: texto });
  };

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!venda || !elegibilidade || !previa) return;
    setErro(null);
    if (!turnoId) return setErro('Abra o caixa na aba PDV: a restituição em dinheiro sai do seu turno.');
    if (leitura.invalidas.length > 0) return setErro(`Quantidade inválida ou acima do elegível: ${leitura.invalidas.join(', ')}.`);
    if (leitura.lidas.size === 0) return setErro('Informe a quantidade de ao menos um item.');
    if (!motivo.trim()) return setErro('Informe o motivo da devolução.');
    if (previa.semPoliticaDoExcedente)
      return setErro(`O excedente de ${reais(previa.aRestituir)} depende da política da loja, que ainda não foi aprovada. Devolva até o saldo em aberto do fiado ou peça a definição à gerência.`);
    const restituicoes: NovaDevolucao['restituicoes'] = [];
    let soma = 0;
    for (const meio of Object.keys(MEIOS) as MeioPagamento[]) {
      const texto = valorDoMeio(meio).trim();
      if (!texto) continue;
      const centavos = lerValorEmCentavos(texto);
      if (centavos === null) return setErro(`Valor inválido em ${MEIOS[meio]} (ex.: 10,00).`);
      const referencia = (referencias[meio] ?? '').trim();
      if (exigeReferencia(meio) && !referencia) return setErro(`Informe a referência do estorno confirmado em ${MEIOS[meio]}.`);
      soma += centavos;
      restituicoes.push({ meio, valor: centavos / 100, ...(exigeReferencia(meio) ? { referenciaExterna: referencia } : {}) });
    }
    if (soma !== previa.aRestituir) return setErro(`As restituições somam ${reais(soma)}, mas o valor a restituir é ${reais(previa.aRestituir)}.`);
    const itens = elegibilidade.itens
      .filter((i) => leitura.lidas.has(i.vendaItemId))
      .map((i) => ({ vendaItemId: i.vendaItemId, quantidade: leitura.lidas.get(i.vendaItemId)! / MILESIMOS, destino: destinos[i.vendaItemId] ?? ('REVENDA' as const) }));
    const assinatura = JSON.stringify({ v: venda.id, turnoId, motivo: motivo.trim(), itens, restituicoes });
    if (tentativa.current?.assinatura !== assinatura) tentativa.current = { assinatura, chave: novaChaveOperacao() };
    setEnviando(true);
    try {
      const resultado = await servico.devolver(venda.id, { chaveOperacao: tentativa.current.chave, turnoId, motivo: motivo.trim(), itens, restituicoes });
      setRegistrada(resultado);
      setVenda(null);
      setElegibilidade(null);
      carregarLista();
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <section className="devolucao" aria-label="Devolução de venda">
      <h2>Devolução de venda</h2>
      {!turnoId && (
        <p role="status" className="estado estado--alerta">
          ⚠ Nenhum turno aberto: abra o caixa na aba PDV para registrar devoluções.
        </p>
      )}
      {registrada && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ Devolução {registrada.numero} registrada: {reais(paraCentavos(registrada.valorTotal))} devolvidos
          {registrada.valorAbatido ? `, ${reais(paraCentavos(registrada.valorAbatido))} abatidos do saldo de fiado` : ''}
          {registrada.restituicoes.length > 0
            ? `; restituídos ${registrada.restituicoes.map((r) => `${reais(paraCentavos(r.valor))} em ${MEIOS[r.meio]}`).join(' e ')}`
            : ''}
          .
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}

      {!venda || !elegibilidade || !previa ? (
        <div className="devolucao__busca">
          <form onSubmit={(e) => void buscar(e)} role="search" className="devolucao__numero">
            <label>
              Número da venda
              <input value={numero} onChange={(e) => digitarNumero(e.target.value)} inputMode="numeric" autoComplete="off" />
            </label>
            <button type="submit" disabled={buscando || !numero.trim()}>
              {buscando ? 'Buscando…' : 'Buscar'}
            </button>
          </form>
          {!busca && <p>A lista mostra as vendas recentes. Para uma mais antiga, digite o número e toque em Buscar.</p>}
          {!busca && vendas === null ? (
            <p>Carregando vendas…</p>
          ) : visiveis.length === 0 ? (
            <p role="status">{busca ? `Venda ${busca.numero} não encontrada nesta loja.` : 'Nenhuma venda recente encontrada.'}</p>
          ) : (
            <ul className="devolucao__vendas">
              {visiveis.map((v) => (
                <li key={v.id}>
                  <button type="button" onClick={() => void escolher(v)}>
                    Venda {v.numero} · {reais(paraCentavos(v.total))} · {new Date(v.criadoEm).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })}
                    {v.fiado > 0 ? ' · fiado' : ''}
                  </button>
                </li>
              ))}
            </ul>
          )}
        </div>
      ) : (
        <form onSubmit={(e) => void enviar(e)} aria-label="Registrar devolução" className="devolucao__form">
          <h3>
            Venda {elegibilidade.numero} · {SITUACAO[elegibilidade.situacao]}
          </h3>
          {elegibilidade.situacao === 'CANCELADA' || elegibilidade.situacao === 'DEVOLVIDA' ? (
            <p className="estado estado--alerta">⚠ Esta venda não tem mais itens elegíveis.</p>
          ) : null}
          <ul className="devolucao__itens">
            {elegibilidade.itens.map((item) => (
              <li key={item.vendaItemId}>
                <strong>{item.descricao}</strong>
                <span>
                  Vendido {formatarQuantidade(Math.round(item.quantidade * MILESIMOS), item.unidade)} · já devolvido{' '}
                  {formatarQuantidade(Math.round(item.quantidadeDevolvida * MILESIMOS), item.unidade)} · elegível{' '}
                  {formatarQuantidade(Math.round(item.quantidadeElegivel * MILESIMOS), item.unidade)} {item.unidade}
                </span>
                {item.promocoes && item.promocoes.length > 0 && (
                  <span className="devolucao__promocao" role="note">
                    Vendido em promoção{item.precoUnitario != null ? ` (preço de tabela ${reais(paraCentavos(item.precoUnitario))})` : ''}:{' '}
                    {item.promocoes.map((a) => `${a.nome} −${reais(paraCentavos(a.desconto))}`).join(' + ')}. A devolução devolve o valor
                    pago, proporcional ao total da linha ({reais(paraCentavos(item.total))}).
                  </span>
                )}
                <label>
                  Devolver ({item.descricao})
                  <input
                    value={quantidades[item.vendaItemId] ?? ''}
                    onChange={(e) => setQuantidades({ ...quantidades, [item.vendaItemId]: e.target.value })}
                    inputMode="decimal"
                    autoComplete="off"
                    disabled={item.quantidadeElegivel <= 0}
                  />
                </label>
                <label>
                  Destino ({item.descricao})
                  <select value={destinos[item.vendaItemId] ?? 'REVENDA'} onChange={(e) => setDestinos({ ...destinos, [item.vendaItemId]: e.target.value as DestinoDevolucao })}>
                    <option value="REVENDA">Volta ao estoque para revenda</option>
                    <option value="DESCARTE">Descarte (avaria ou validade)</option>
                  </select>
                </label>
              </li>
            ))}
          </ul>
          <label>
            Motivo
            <input value={motivo} onChange={(e) => setMotivo(e.target.value)} autoComplete="off" />
          </label>

          <div className="devolucao__previa" aria-live="polite">
            <p>Valor devolvido: {reais(previa.valorTotal)}</p>
            {elegibilidade.saldoFiadoEmAberto != null && (
              <>
                <p>
                  Saldo de fiado em aberto: {reais(paraCentavos(elegibilidade.saldoFiadoEmAberto))} · abatido nesta devolução: {reais(previa.abatimento)}
                </p>
                {previa.semPoliticaDoExcedente && (
                  <p role="alert" className="estado estado--erro">
                    ✖ Excedente de {reais(previa.aRestituir)}: a loja ainda não aprovou a política para o excedente da devolução de fiado. A API recusa; devolva até o saldo em aberto.
                  </p>
                )}
              </>
            )}
            <p>A restituir ao cliente: {reais(previa.aRestituir)}</p>
          </div>

          {previa.aRestituir > 0 && !previa.semPoliticaDoExcedente && (
            <fieldset>
              <legend>Restituição por meio de pagamento</legend>
              {elegibilidade.meios
                .filter((m) => m.elegivel > 0)
                .map((m) => (
                  <div key={m.meio} className="devolucao__meio">
                    <label>
                      {MEIOS[m.meio]} (R$, até {reais(paraCentavos(m.elegivel))})
                      <input value={valorDoMeio(m.meio)} onChange={(e) => editarMeio(m.meio, e.target.value)} inputMode="decimal" autoComplete="off" />
                    </label>
                    {exigeReferencia(m.meio) && (
                      <label>
                        Referência do estorno ({MEIOS[m.meio]})
                        <input value={referencias[m.meio] ?? ''} onChange={(e) => setReferencias({ ...referencias, [m.meio]: e.target.value })} autoComplete="off" />
                      </label>
                    )}
                  </div>
                ))}
            </fieldset>
          )}

          <div className="devolucao__acoes">
            <button type="submit" disabled={enviando || previa.semPoliticaDoExcedente || previa.valorTotal === 0}>
              {enviando ? 'Registrando…' : 'Registrar devolução'}
            </button>
            <button
              type="button"
              onClick={() => {
                setVenda(null);
                setElegibilidade(null);
                setErro(null);
              }}
            >
              Voltar às vendas
            </button>
          </div>
        </form>
      )}
    </section>
  );
}
