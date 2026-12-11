import { consultarSaude, type SaudeResposta } from '@mercadinho/contracts';
import { useEffect, useState } from 'react';

type Estado =
  | { tipo: 'carregando' }
  | { tipo: 'ok'; saude: SaudeResposta }
  | { tipo: 'erro'; mensagem: string };

/** No Desktop a consulta passa pelo IPC do preload; na Web usa fetch. */
export function buscarSaude(): Promise<SaudeResposta> {
  return window.mercadinho ? window.mercadinho.consultarSaude() : consultarSaude(import.meta.env.VITE_API_URL ?? '');
}

export function App() {
  const [estado, setEstado] = useState<Estado>({ tipo: 'carregando' });

  useEffect(() => {
    let ativo = true;
    buscarSaude()
      .then((saude) => ativo && setEstado({ tipo: 'ok', saude }))
      .catch((e: unknown) => ativo && setEstado({ tipo: 'erro', mensagem: e instanceof Error ? e.message : 'Falha desconhecida' }));
    return () => {
      ativo = false;
    };
  }, []);

  return (
    <main>
      <h1>Sistema Mercadinho</h1>
      <section aria-live="polite">
        {estado.tipo === 'carregando' && <p>Verificando API…</p>}
        {estado.tipo === 'ok' && (
          <p className={`estado ${estado.saude.status === 'UP' ? 'estado--ok' : 'estado--erro'}`}>
            ✔ API: {estado.saude.status} · Banco: {estado.saude.banco}
          </p>
        )}
        {estado.tipo === 'erro' && <p className="estado estado--erro">✖ API indisponível: {estado.mensagem}</p>}
      </section>
    </main>
  );
}
