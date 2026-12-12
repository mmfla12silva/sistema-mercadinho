import type { ResultadoPeriferico, StatusPerifericos } from '@mercadinho/contracts';
import { useEffect, useState } from 'react';

type Bridge = NonNullable<Window['mercadinho']>['perifericos'];

const ROTULO = { CONFIGURADO: 'configurado', NAO_CONFIGURADO: 'não configurado' } as const;

/**
 * Painel de homologação dos periféricos do terminal (Desktop): mostra o que está configurado e permite
 * imprimir a página de teste, abrir a gaveta e ler a balança. Configurado não prova que responde: use os testes.
 * Os testes de equipamento ficam com quem pode autorizar (gerente); o operador vê só a situação.
 */
export function Perifericos({ bridge, podeTestar }: { bridge: Bridge; podeTestar: boolean }) {
  const [status, setStatus] = useState<StatusPerifericos | null>(null);
  const [resultado, setResultado] = useState<string | null>(null);

  useEffect(() => {
    let ativo = true;
    bridge.status().then((s) => ativo && setStatus(s)).catch(() => ativo && setResultado('Não foi possível ler a configuração dos periféricos.'));
    return () => {
      ativo = false;
    };
  }, [bridge]);

  async function testar(nome: string, operacao: () => Promise<ResultadoPeriferico | ResultadoPeriferico<number>>) {
    setResultado(`${nome}: aguardando…`);
    try {
      const r = await operacao();
      setResultado(
        r.ok ? `✔ ${nome}: ok${'valor' in r ? ` (${r.valor.toFixed(3).replace('.', ',')} kg)` : ''}` : `✖ ${nome}: ${r.mensagem}`,
      );
    } catch (e) {
      setResultado(`✖ ${nome}: ${e instanceof Error ? e.message : 'falha'}`);
    }
  }

  return (
    <section className="entrada" aria-label="Periféricos do terminal">
      <h2>Periféricos</h2>
      {status ? (
        <ul>
          <li>Impressora térmica: {ROTULO[status.impressora]} ({status.colunas} colunas)</li>
          <li>Gaveta: {ROTULO[status.gaveta]}</li>
          <li>Balança: {ROTULO[status.balanca]}</li>
          <li>Leitor de código de barras: opera como teclado (teste no campo de busca do PDV)</li>
        </ul>
      ) : (
        <p>Lendo configuração…</p>
      )}
      {podeTestar ? (
        <div className="pdv__acoes">
          <button type="button" onClick={() => void testar('Página de teste', () => bridge.imprimirTeste())}>Imprimir teste</button>
          <button type="button" onClick={() => void testar('Gaveta', () => bridge.abrirGaveta())}>Abrir gaveta</button>
          <button type="button" onClick={() => void testar('Balança', () => bridge.lerPeso())}>Ler balança</button>
        </div>
      ) : (
        <p className="pdv__ajuda">Os testes de equipamento exigem o perfil de gerente.</p>
      )}
      {resultado && <p role="status">{resultado}</p>}
    </section>
  );
}
