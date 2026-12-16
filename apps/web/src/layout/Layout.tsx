import { ESTADOS_SEMANTICOS } from '@mercadinho/contracts';
import { Fragment, useEffect, useRef, useState, type ReactNode } from 'react';
import { Icone } from './Icones';
import { Marca } from './Marca';

export interface ItemMenu {
  id: string;
  rotulo: string;
  /** Símbolo decorativo; o rótulo é quem nomeia o item. */
  icone: string;
  /** Grupo do menu lateral (Operação, Cadastros, Sistema); o título aparece quando o grupo muda. Só na lateral. */
  grupo?: string;
  /** Pendências a mostrar ao lado do rótulo. */
  contagem?: number;
}

export interface StatusRodape {
  online: boolean;
  /** Operações guardadas no aparelho aguardando envio (contagens e vendas de contingência). */
  pendencias: number;
  /** Itens que a API recusou ou que pedem decisão. */
  comProblema: number;
  sincronizando?: boolean;
  /** Terminal reaberto sem rede com a sessão ainda não confirmada. */
  semRevalidar?: boolean;
}

const CHAVE_MENU = 'mercadinho.menu-recolhido';
const lerRecolhido = () => {
  try {
    return window.localStorage?.getItem(CHAVE_MENU) === '1';
  } catch {
    return false;
  }
};

/**
 * Teclado de tela aberto: o visualViewport encolhe bem abaixo da maior altura vista nesta largura. Vale para os dois
 * modos de teclado dos navegadores (que redimensionam ou não o layout). Leitor por cabo ou Bluetooth não abre teclado
 * e, por isso, não esconde a navegação, ao contrário de uma regra baseada só em foco de campo.
 */
function useTecladoAberto(): boolean {
  const [aberto, setAberto] = useState(false);
  useEffect(() => {
    const vv = window.visualViewport;
    if (!vv) return;
    let largura = window.innerWidth;
    let referencia = Math.max(window.innerHeight, vv.height);
    const atualizar = () => {
      if (window.innerWidth !== largura) {
        largura = window.innerWidth; // girou a tela: mede de novo
        referencia = Math.max(window.innerHeight, vv.height);
      }
      referencia = Math.max(referencia, vv.height);
      setAberto(vv.height < referencia * 0.75);
    };
    vv.addEventListener('resize', atualizar);
    return () => vv.removeEventListener('resize', atualizar);
  }, []);
  return aberto;
}

/** Texto do rodapé: sempre palavra e ícone além da cor (conexão e sincronização). */
export function resumoStatus(s: StatusRodape): { conexao: string; sincronizacao: string; estado: 'sucesso' | 'alerta' | 'sincronizando' | 'offline' | 'erro' } {
  const conexao = s.online ? `${ESTADOS_SEMANTICOS.sucesso.icone} Conectado` : `${ESTADOS_SEMANTICOS.offline.icone} Sem conexão (modo offline)`;
  if (s.sincronizando) return { conexao, sincronizacao: `${ESTADOS_SEMANTICOS.sincronizando.icone} Sincronizando…`, estado: 'sincronizando' };
  if (s.comProblema > 0) {
    return { conexao, sincronizacao: `${ESTADOS_SEMANTICOS.erro.icone} ${s.comProblema} pendência(s) com problema${s.pendencias > 0 ? `, ${s.pendencias} aguardando envio` : ''}`, estado: 'erro' };
  }
  if (s.pendencias > 0) return { conexao, sincronizacao: `${ESTADOS_SEMANTICOS.alerta.icone} ${s.pendencias} pendência(s) aguardando envio`, estado: 'alerta' };
  if (!s.online) return { conexao, sincronizacao: `${ESTADOS_SEMANTICOS.offline.icone} Sincroniza ao reconectar`, estado: 'offline' };
  return { conexao, sincronizacao: `${ESTADOS_SEMANTICOS.sucesso.icone} Tudo sincronizado`, estado: 'sucesso' };
}

/**
 * Estrutura da área autenticada, igual nos canais com interface React (Web, PWA e Desktop):
 * cabeçalho fixo, navegação e rodapé de status fixo, sem encobrir o conteúdo. O CSS decide a forma:
 * telas largas têm menu lateral recolhível; telas pequenas (PWA no celular) têm barra de navegação inferior.
 * Um único `<nav>` serve às duas formas, para o teclado e os leitores de tela não encontrarem menu duplicado.
 * `data-canal="desktop"` troca o cabeçalho pelo do operador, terminal e turno.
 */
export function Shell({ canal, loja, operador, perfil, terminal, turno, itens, ativo, aoSelecionar, status, aoTrocar, aoTrocarLoja, aoSair, children }: {
  canal: 'web' | 'desktop';
  loja: string;
  operador: string;
  perfil: string;
  terminal?: string;
  /** Resumo do turno, ex.: "aberto às 08:00". */
  turno?: string;
  itens: ItemMenu[];
  ativo: string;
  aoSelecionar: (id: string) => void;
  status: StatusRodape;
  aoTrocar: () => void;
  /** Encerra a sessão e volta à entrada para escolher outra loja. */
  aoTrocarLoja?: () => void;
  aoSair: () => void;
  children: ReactNode;
}) {
  const [recolhido, setRecolhido] = useState(lerRecolhido);
  useEffect(() => {
    try {
      window.localStorage?.setItem(CHAVE_MENU, recolhido ? '1' : '0');
    } catch {
      // preferência de tela: sem armazenamento, vale só nesta sessão
    }
  }, [recolhido]);
  const r = resumoStatus(status);
  const teclado = useTecladoAberto();
  const nav = useRef<HTMLElement>(null);
  // Na barra inferior (celular) a faixa rola na horizontal: leva a área ativa para a vista ao abrir e ao trocar.
  useEffect(() => {
    nav.current?.querySelector<HTMLElement>('button[aria-pressed="true"]')?.scrollIntoView?.({ inline: 'center', block: 'nearest' });
  }, [ativo]);

  return (
    <div className="shell" data-canal={canal} data-menu={recolhido ? 'recolhido' : 'aberto'} data-teclado={teclado ? 'aberto' : 'fechado'}>
      <a className="shell__pular" href="#conteudo">
        Ir para o conteúdo
      </a>
      <header className="shell__cabecalho">
        <div className="shell__marca">
          <span className="shell__marca-completa">
            <Marca variante="completa" nomeLoja={loja} />
          </span>
          <span className="shell__marca-compacta">
            <Marca variante="compacta" />
            <strong className="shell__loja" title={loja}>{loja}</strong>
          </span>
        </div>
        <div className="operador">
          <span>
            Operador: <strong>{operador}</strong> · {perfil}
            {canal === 'desktop' && (
              <>
                {' · '}
                Terminal: {terminal ?? 'não definido'} · Turno: {turno ?? 'sem turno aberto'}
              </>
            )}
          </span>
          <button type="button" onClick={aoTrocar}>
            Trocar operador
          </button>
          {aoTrocarLoja && (
            <button type="button" onClick={aoTrocarLoja}>
              Trocar de loja
            </button>
          )}
          <button type="button" onClick={aoSair}>
            Sair
          </button>
        </div>
      </header>

      <nav ref={nav} aria-label="Áreas" className="shell__nav abas">
        <button type="button" className="shell__alternar" aria-expanded={!recolhido} aria-label={recolhido ? 'Expandir menu' : 'Recolher menu'} onClick={() => setRecolhido((v) => !v)}>
          <span aria-hidden="true">{recolhido ? '»' : '«'}</span>
        </button>
        {itens.map((i, n) => (
          <Fragment key={i.id}>
            {i.grupo && i.grupo !== itens[n - 1]?.grupo && (
              <span className="shell__grupo" aria-hidden="true">
                {i.grupo}
              </span>
            )}
          <button type="button" aria-pressed={ativo === i.id} aria-current={ativo === i.id ? 'page' : undefined} onClick={() => aoSelecionar(i.id)}>
            <span className="shell__icone" aria-hidden="true">
              <Icone id={i.id} alternativo={i.icone} />
            </span>
            <span className="shell__rotulo">
              {i.rotulo}
              {i.contagem ? ` (${i.contagem})` : ''}
            </span>
          </button>
          </Fragment>
        ))}
      </nav>

      <div className="shell__conteudo" id="conteudo" tabIndex={-1}>
        {children}
      </div>

      <footer className="shell__rodape" aria-label="Status de conexão e sincronização" data-estado={r.estado}>
        <span data-testid="status-conexao">{r.conexao}</span>
        <span data-testid="status-sincronizacao" role="status">
          {r.sincronizacao}
        </span>
        {status.semRevalidar && <span>{ESTADOS_SEMANTICOS.alerta.icone} Sessão sem revalidar</span>}
      </footer>
    </div>
  );
}
