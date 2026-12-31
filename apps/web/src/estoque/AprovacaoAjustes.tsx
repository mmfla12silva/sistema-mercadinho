import { ErroApi, type AjusteEstoque, type StatusAjusteEstoque, type TipoAjusteEstoque } from '@mercadinho/contracts';
import { useCallback, useState, type FormEvent } from 'react';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';

export interface ServicoAjustes {
  ajustes: (filtro?: { status?: StatusAjusteEstoque; limite?: number; deslocamento?: number }) => Promise<AjusteEstoque[]>;
  aprovarAjuste: (ajusteId: string) => Promise<AjusteEstoque>;
  rejeitarAjuste: (ajusteId: string, motivo: string) => Promise<AjusteEstoque>;
}

const TIPOS: Record<TipoAjusteEstoque, string> = {
  CONTAGEM: 'Contagem',
  PERDA: 'Perda',
  AJUSTE: 'Ajuste',
};
const STATUS: Record<StatusAjusteEstoque, string> = {
  PENDENTE: 'Pendente',
  APROVADO: 'Aprovado',
  REJEITADO: 'Rejeitado',
  SEM_DIVERGENCIA: 'Sem divergência',
};

const qtd = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
const sinal = (n: number) => `${n > 0 ? '+' : ''}${qtd(n)}`;
const dataHora = (iso: string) =>
  new Date(iso).toLocaleString('pt-BR', {
    dateStyle: 'short',
    timeStyle: 'short',
  });
const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';
/** Soma em milésimos para não acumular erro de ponto flutuante. */
const somar = (a: number, b: number) => (Math.round(a * 1000) + Math.round(b * 1000)) / 1000;

/**
 * Aprovação de ajustes de estoque: contagens com divergência, perdas e ajustes aguardam a decisão de quem tem
 * AJUSTE_APROVAR. A aprovação soma a variação ao saldo atual (não ao saldo do registro); a rejeição exige motivo e
 * não altera o saldo. Alçada, saldo negativo e conflito são decididos pela API; a tela mostra o erro. Exige conexão.
 */
export function AprovacaoAjustes({
  servico,
  podeDecidir,
  podeAlcadaSuperior = false,
  usuarioId,
}: {
  servico: ServicoAjustes;
  podeDecidir: boolean;
  /** Quem tem ALCADA_SUPERIOR aprova ajustes acima da alçada da loja. */
  podeAlcadaSuperior?: boolean;
  /** Quem pediu o ajuste não o aprova (só com alçada superior); a API recusa a autoaprovação. */
  usuarioId?: string;
}) {
  const proprio = (a: AjusteEstoque) => !!usuarioId && a.solicitanteId === usuarioId;
  const [status, setStatus] = useState<StatusAjusteEstoque | ''>('PENDENTE');
  const [erroAcao, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [rejeitando, setRejeitando] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState<string | null>(null);

  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) => servico.ajustes({ ...(status ? { status } : {}), limite, deslocamento }),
    [servico, status],
  );
  const pagina = useListaPaginada(buscarPagina);
  const { lista } = pagina;
  const erro = erroAcao ?? (pagina.falha ? mensagem(pagina.falha) : null);

  async function aprovar(a: AjusteEstoque) {
    setOcupado(a.id);
    setOk(null);
    setErro(null);
    try {
      const r = await servico.aprovarAjuste(a.id);
      setOk(`Ajuste de ${a.descricao} aprovado: saldo ${qtd(somar(r.saldoAtual, 0))}.`);
    } catch (e) {
      setErro(mensagem(e));
    } finally {
      setOcupado(null);
      pagina.recarregar();
    }
  }

  return (
    <section className="gestao" aria-label="Aprovação de ajustes">
      <h2>Ajustes de estoque</h2>
      {ok && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__barra">
        <label>
          Situação
          <select value={status} onChange={(e) => { setErro(null); setStatus(e.target.value as StatusAjusteEstoque | ''); }}>
            <option value="">Todas</option>
            {(Object.keys(STATUS) as StatusAjusteEstoque[]).map((s) => (
              <option key={s} value={s}>
                {STATUS[s]}
              </option>
            ))}
          </select>
        </label>
        <button type="button" onClick={() => { setErro(null); pagina.recarregar(); }}>
          Atualizar
        </button>
      </div>

      {lista === null ? (
        <p>Carregando ajustes…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum ajuste encontrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de ajustes">
          {lista.map((a) => {
            const depois = somar(a.saldoAtual, a.variacao);
            const mudou = a.saldoAtual !== a.saldoSistema;
            return (
              <li key={a.id} className="gestao__cartao">
                <strong>
                  {TIPOS[a.tipo]} · {a.descricao}
                </strong>
                <span className="gestao__sku">
                  {a.sku} · {dataHora(a.criadoEm)} · {a.solicitanteNome ? `por ${a.solicitanteNome}` : 'solicitante não identificado'}
                </span>
                <span className="gestao__preco">
                  Variação {sinal(a.variacao)} {a.unidade}
                </span>
                <span className="gestao__sku">
                  Saldo no registro {qtd(a.saldoSistema)}
                  {a.quantidadeContada != null ? ` · contado ${qtd(a.quantidadeContada)}` : ''} · saldo atual {qtd(a.saldoAtual)}
                </span>
                {mudou && a.status === 'PENDENTE' && (
                  <span role="note">O saldo mudou desde o registro. A variação será somada ao saldo atual.</span>
                )}
                <span>Motivo: {a.motivo}</span>
                <span className={a.status === 'PENDENTE' ? 'gestao__etiqueta' : 'gestao__etiqueta gestao__etiqueta--ok'}>
                  {STATUS[a.status]}
                </span>
                {a.decisaoMotivo && <span>Decisão: {a.decisaoMotivo}</span>}
                {a.exigeAlcadaSuperior && a.status === 'PENDENTE' && (
                  <span role="note" className="gestao__etiqueta">
                    Exige alçada superior
                  </span>
                )}
                {podeDecidir && a.status === 'PENDENTE' && a.exigeAlcadaSuperior && !podeAlcadaSuperior && (
                  <span className="gestao__dica">
                    Este ajuste passa da alçada da loja. Só quem tem alçada superior pode aprová-lo; você ainda pode rejeitar.
                  </span>
                )}
                {podeDecidir && a.status === 'PENDENTE' && proprio(a) && !podeAlcadaSuperior && (
                  <span className="gestao__dica">Você pediu este ajuste: outra pessoa precisa aprová-lo. Você ainda pode rejeitar.</span>
                )}
                {podeDecidir && a.status === 'PENDENTE' && (
                  <>
                    <span className="gestao__dica">
                      Aprovando: saldo {qtd(a.saldoAtual)} → {qtd(depois)}
                      {depois < 0 ? ' (ficará negativo)' : ''}
                    </span>
                    <div className="gestao__acoes">
                      <button
                        type="button"
                        disabled={ocupado === a.id || (a.exigeAlcadaSuperior === true && !podeAlcadaSuperior) || (proprio(a) && !podeAlcadaSuperior)}
                        onClick={() => void aprovar(a)}
                      >
                        Aprovar {a.sku}
                      </button>
                      <button type="button" onClick={() => setRejeitando(rejeitando === a.id ? null : a.id)}>
                        {rejeitando === a.id ? 'Cancelar rejeição' : `Rejeitar ${a.sku}`}
                      </button>
                    </div>
                    {rejeitando === a.id && (
                      <FormRejeicao
                        servico={servico}
                        ajuste={a}
                        aoRejeitar={() => {
                          setRejeitando(null);
                          setOk(`Ajuste de ${a.descricao} rejeitado. O saldo não foi alterado.`);
                          pagina.recarregar();
                        }}
                      />
                    )}
                  </>
                )}
              </li>
            );
          })}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="ajustes" />
    </section>
  );
}

function FormRejeicao({ servico, ajuste, aoRejeitar }: { servico: ServicoAjustes; ajuste: AjusteEstoque; aoRejeitar: () => void }) {
  const [motivo, setMotivo] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (motivo.trim().length < 3) return setErro('Informe o motivo da rejeição (ao menos 3 caracteres).');
    setErro(null);
    setEnviando(true);
    try {
      await servico.rejeitarAjuste(ajuste.id, motivo.trim());
      aoRejeitar();
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label={`Rejeitar ajuste ${ajuste.sku}`}>
      <label>
        Motivo da rejeição
        <input value={motivo} onChange={(e) => setMotivo(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Rejeitando…' : 'Confirmar rejeição'}
        </button>
      </div>
    </form>
  );
}
