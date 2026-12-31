import { Component, lazy, Suspense, type ComponentType, type ReactNode } from 'react';

/** Tela baixada só quando é aberta. PDV, contagem e contingência ficam no pacote principal: precisam abrir sem rede. */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export function sobDemanda<N extends string, C extends ComponentType<any>>(carregar: () => Promise<Record<N, C>>, nome: N) {
  return lazy(async () => ({ default: (await carregar())[nome] }));
}

/**
 * Espera a tela chegar. Se o arquivo não vier (conexão caiu ou uma versão nova substituiu a antiga), explica e oferece
 * recarregar, mantendo cabeçalho e menu. Recarregar é sempre escolha de quem está usando.
 */
export class TelaSobDemanda extends Component<{ children: ReactNode; recarregar?: () => void }, { falhou: boolean }> {
  state = { falhou: false };

  static getDerivedStateFromError() {
    return { falhou: true };
  }

  render() {
    if (this.state.falhou) {
      return (
        <div role="alert" className="estado estado--erro">
          <p>✖ Não foi possível abrir esta tela. A conexão pode ter caído ou o sistema foi atualizado.</p>
          <button type="button" onClick={this.props.recarregar ?? (() => window.location.reload())}>
            Recarregar
          </button>
        </div>
      );
    }
    return <Suspense fallback={<p role="status">Abrindo…</p>}>{this.props.children}</Suspense>;
  }
}
