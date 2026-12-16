import { ErroApi, classificarFalhaDeAcesso, type RelatorioOrigem as Origem } from '@mercadinho/contracts';
import { useEffect, useState } from 'react';
import { NOME_RELATORIO, carregarOrigem, type FontesOrigem, type RelatorioMontado } from './origem';

export interface RelatorioOrigemProps {
  origem: Origem;
  /** Período do painel, preservado ao abrir e ao voltar. */
  de: string;
  ate: string;
  fontes: FontesOrigem;
  online: boolean;
  aoVoltar: () => void;
}

/** Valor monetário ("R$ 1,00", "-R$ 1,00") ou número puro ("412", "1.234,5"); datas e textos ficam de fora. */
const NUMERICO = /^-?(R\$\s?)?\d[\d.]*(,\d+)?$/;

type Estado = { tipo: 'carregando' } | { tipo: 'ok'; relatorio: RelatorioMontado } | { tipo: 'erro'; mensagem: string };

/** Relatório de origem de um indicador, aberto com o mesmo período do painel. Os números vêm da mesma fonte do indicador. */
export function RelatorioOrigem({ origem, de, ate, fontes, online, aoVoltar }: RelatorioOrigemProps) {
  const [estado, setEstado] = useState<Estado>({ tipo: 'carregando' });
  const [tentativa, setTentativa] = useState(0);

  useEffect(() => {
    if (!online) {
      setEstado({ tipo: 'erro', mensagem: 'Sem conexão: o relatório precisa da API.' });
      return;
    }
    let ativo = true;
    setEstado({ tipo: 'carregando' });
    carregarOrigem(origem, de, ate, fontes).then(
      (relatorio) => ativo && setEstado({ tipo: 'ok', relatorio }),
      (e: unknown) => {
        if (!ativo) return;
        const falha = classificarFalhaDeAcesso(e);
        setEstado({
          tipo: 'erro',
          mensagem: falha.tipo === 'sem-acesso' ? falha.mensagem : e instanceof ErroApi ? e.message : 'Não foi possível carregar o relatório. Tente novamente.',
        });
      },
    );
    return () => {
      ativo = false;
    };
  }, [origem, de, ate, fontes, online, tentativa]);

  return (
    <section className="origem" aria-labelledby="origem-titulo">
      <p>
        <button type="button" onClick={aoVoltar}>
          ← Voltar ao painel
        </button>
      </p>
      <h2 id="origem-titulo">{NOME_RELATORIO[origem]}</h2>
      <p className="origem__periodo">
        Período preservado do painel: {de.split('-').reverse().join('/')} a {ate.split('-').reverse().join('/')}.
      </p>
      {estado.tipo === 'carregando' && <p role="status">Carregando relatório…</p>}
      {estado.tipo === 'erro' && (
        <p role="alert" className="estado estado--erro">
          ✖ {estado.mensagem}{' '}
          <button type="button" onClick={() => setTentativa((t) => t + 1)} disabled={!online}>
            Tentar novamente
          </button>
        </p>
      )}
      {estado.tipo === 'ok' && (
        <>
          {estado.relatorio.semPeriodo && (
            <p role="note" className="estado estado--alerta">
              ℹ {estado.relatorio.semPeriodo}
            </p>
          )}
          <dl className="origem__resumo">
            {estado.relatorio.resumo.map((r) => (
              <div key={r.rotulo}>
                <dt>{r.rotulo}</dt>
                <dd>{r.valor}</dd>
              </div>
            ))}
          </dl>
          {estado.relatorio.tabelas.map((t) => {
            // coluna numérica (R$ ou número puro, em todas as linhas) fica à direita, como nas demais telas
            const numerica = t.colunas.map((_, j) => t.linhas.length > 0 && t.linhas.every((l) => NUMERICO.test(l[j] ?? '')));
            return (
            <div key={t.titulo} className="origem__tabela">
              <table>
                <caption>{t.titulo}</caption>
                <thead>
                  <tr>
                    {t.colunas.map((c, j) => (
                      <th key={c} scope="col" className={numerica[j] ? 'num' : undefined}>
                        {c}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {t.linhas.length === 0 ? (
                    <tr>
                      <td colSpan={t.colunas.length}>{t.vazio}</td>
                    </tr>
                  ) : (
                    t.linhas.map((l, i) => (
                      <tr key={i}>
                        {l.map((c, j) => (
                          <td key={j} className={numerica[j] ? 'num' : undefined}>{c}</td>
                        ))}
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
            );
          })}
        </>
      )}
    </section>
  );
}
