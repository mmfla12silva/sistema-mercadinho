import { ErroApi, type Produto } from '@mercadinho/contracts';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Janela } from '../layout/Janela';
import type { Armazenamento, Escopo } from '../offline/armazenamento';
import type { ApiCatalogo } from '../offline/catalogo';
import type { EstadoOperacao, OperacaoFila } from '../offline/fila';
import {
  lerRascunhoContagem,
  removerRascunhoContagem,
  salvarRascunhoContagem,
  type RascunhoContagem,
} from '../offline/rascunho';
import { novaContagem, type Sincronizacao } from '../offline/sincronizacao';
import { MILESIMOS, lerQuantidade, unidadeInteira } from '../pdv/dinheiro';

export interface ContagemProps {
  catalogo: ApiCatalogo;
  arm: Armazenamento;
  escopo: Escopo;
  online: boolean;
  sync: Sincronizacao;
  gerarChave?: () => string;
}

const ROTULO: Record<EstadoOperacao, string> = {
  PENDENTE: '⏳ Pendente de envio',
  ENVIANDO: '⏳ Enviando',
  ENVIADA: '✔ Enviada',
  REJEITADA: '✖ Rejeitada',
  CONFLITO: '⚠ Conflito',
  SEM_PERMISSAO: '✖ Sem permissão',
};

export const formatarDataHora = (iso?: string) =>
  iso ? new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' }) : 'nunca';

/** Contagem aceita zero (prateleira vazia); fora isso vale a regra de quantidade do PDV. */
export function lerContagem(texto: string, unidade: Produto['unidade']): number | null {
  if (/^0+(?:[.,]0{1,3})?$/.test(texto.trim())) return 0;
  const milesimos = lerQuantidade(texto, unidade);
  if (milesimos === null || (unidadeInteira(unidade) && milesimos % MILESIMOS !== 0)) return null;
  return milesimos / MILESIMOS;
}

const novaChave = () => crypto.randomUUID();

/**
 * Contagem de estoque que funciona sem rede: o catálogo vem do aparelho quando a API não responde, o
 * rascunho em preenchimento é guardado a cada alteração e a contagem registrada entra numa fila
 * persistente, enviada com a mesma chave a cada tentativa (a API não duplica o movimento).
 */
export function Contagem({ catalogo, arm, escopo, online, sync, gerarChave = novaChave }: ContagemProps) {
  const [carregado, setCarregado] = useState(false);
  const [rascunho, setRascunho] = useState<RascunhoContagem>({ termo: '', quantidade: '', motivo: '', chaveOperacao: '' });
  const [opcoes, setOpcoes] = useState<Produto[]>([]);
  const [produto, setProduto] = useState<Produto | null>(null);
  const [aviso, setAviso] = useState<{ nivel: 'info' | 'erro'; texto: string } | null>(null);
  const chaveInicial = useRef(gerarChave);
  const [aDescartar, setADescartar] = useState<OperacaoFila | null>(null);
  const tituloFila = useRef<HTMLHeadingElement>(null);
  const focarFila = useRef(false);
  // Depois de a janela fechar (a tela deixa de estar inerte): o botão que a abriu sumiu com o item.
  useEffect(() => {
    if (aDescartar || !focarFila.current) return;
    focarFila.current = false;
    tituloFila.current?.focus();
  }, [aDescartar]);

  // Restaura o rascunho (e o produto escolhido) ao abrir ou recarregar.
  useEffect(() => {
    let ativo = true;
    void (async () => {
      const salvo = await lerRascunhoContagem(arm, escopo);
      if (!ativo) return;
      const base = salvo ?? { termo: '', quantidade: '', motivo: '', chaveOperacao: chaveInicial.current() };
      setRascunho(base);
      setProduto(base.produto ?? null);
      setCarregado(true);
    })();
    return () => {
      ativo = false;
    };
  }, [arm, escopo]);

  function alterar(mudanca: Partial<RascunhoContagem>) {
    const novo = { ...rascunho, ...mudanca };
    setRascunho(novo);
    void salvarRascunhoContagem(arm, escopo, novo);
  }

  async function buscar(e: FormEvent) {
    e.preventDefault();
    const termo = rascunho.termo.trim();
    if (!termo) return;
    try {
      let achados: Produto[];
      try {
        achados = [await catalogo.porCodigo(termo)];
      } catch (falha) {
        if (!(falha instanceof ErroApi && falha.status === 404)) throw falha;
        achados = await catalogo.buscar({ q: termo, limite: 20 });
      }
      setOpcoes(achados);
      if (achados.length === 0) setAviso({ nivel: 'erro', texto: `Nenhum produto para "${termo}".` });
      else if (achados[0] && achados.length === 1) escolher(achados[0]);
      else setAviso({ nivel: 'info', texto: `${achados.length} produtos encontrados. Escolha um.` });
    } catch (falha) {
      setAviso({ nivel: 'erro', texto: falha instanceof Error ? falha.message : 'Falha na busca.' });
    }
  }

  function escolher(p: Produto) {
    setProduto(p);
    setOpcoes([]);
    setAviso(null);
    alterar({ produto: p, termo: p.descricao });
  }

  async function registrar(e: FormEvent) {
    e.preventDefault();
    if (!produto) return setAviso({ nivel: 'erro', texto: 'Escolha o produto contado.' });
    const quantidade = lerContagem(rascunho.quantidade, produto.unidade);
    if (quantidade === null) {
      return setAviso({
        nivel: 'erro',
        texto: unidadeInteira(produto.unidade)
          ? `Informe uma quantidade inteira (${produto.unidade}).`
          : 'Informe a quantidade com até 3 casas decimais.',
      });
    }
    if (rascunho.motivo.trim() && rascunho.motivo.trim().length < 3) {
      return setAviso({ nivel: 'erro', texto: 'O motivo precisa ter ao menos 3 caracteres.' });
    }
    try {
      await sync.fila.enfileirar(novaContagem(rascunho.chaveOperacao, produto, quantidade, rascunho.motivo));
    } catch (falha) {
      return setAviso({ nivel: 'erro', texto: falha instanceof Error ? falha.message : 'Não foi possível guardar a contagem.' });
    }
    await removerRascunhoContagem(arm, escopo);
    setRascunho({ termo: '', quantidade: '', motivo: '', chaveOperacao: gerarChave() });
    setProduto(null);
    setAviso({
      nivel: 'info',
      texto: online ? 'Contagem registrada. Enviando…' : 'Contagem guardada neste aparelho. Será enviada quando a conexão voltar.',
    });
    if (online) void sync.sincronizar();
  }

  async function descartar(chave: string) {
    try {
      await sync.fila.descartar(chave);
    } catch (falha) {
      setAviso({ nivel: 'erro', texto: falha instanceof Error ? falha.message : 'Não foi possível descartar.' });
    }
    focarFila.current = true;
    setADescartar(null);
  }

  if (!carregado) return <p>Carregando contagem…</p>;

  return (
    <section className="contagem" aria-label="Contagem de estoque">
      <h2>Contagem de estoque</h2>
      <p className="contagem__resumo" aria-live="polite">
        {sync.pendentes} pendente(s) · {sync.comProblema} com problema · última sincronização: {formatarDataHora(sync.ultimaSincronizacao)} ·
        catálogo de {formatarDataHora(sync.catalogoAtualizadoEm)}
        {sync.sincronizando && ' · sincronizando…'}
      </p>
      {sync.aviso && (
        <p role="status" className="estado estado--alerta">
          ⚠ {sync.aviso}
        </p>
      )}

      <form onSubmit={buscar} className="contagem__form">
        <label>
          Produto (código de barras, SKU ou nome)
          <input value={rascunho.termo} onChange={(e) => alterar({ termo: e.target.value })} />
        </label>
        <button type="submit">Buscar</button>
      </form>
      {opcoes.length > 1 && (
        <ul className="contagem__opcoes" aria-label="Produtos encontrados">
          {opcoes.map((p) => (
            <li key={p.id}>
              <button type="button" onClick={() => escolher(p)}>
                {p.descricao} · {p.sku}
              </button>
            </li>
          ))}
        </ul>
      )}

      <form onSubmit={registrar} className="contagem__form">
        <p>{produto ? `Contando: ${produto.descricao} (${produto.unidade})` : 'Nenhum produto escolhido.'}</p>
        <label>
          Quantidade contada
          <input inputMode="decimal" value={rascunho.quantidade} onChange={(e) => alterar({ quantidade: e.target.value })} />
        </label>
        <label>
          Motivo (opcional)
          <input value={rascunho.motivo} maxLength={200} onChange={(e) => alterar({ motivo: e.target.value })} />
        </label>
        <button type="submit">{online ? 'Registrar contagem' : 'Guardar contagem offline'}</button>
      </form>
      {aviso && (
        <p role={aviso.nivel === 'erro' ? 'alert' : 'status'} className={`estado ${aviso.nivel === 'erro' ? 'estado--erro' : 'estado--ok'}`}>
          {aviso.nivel === 'erro' ? '✖' : 'ℹ'} {aviso.texto}
        </p>
      )}

      <h3 ref={tituloFila} tabIndex={-1}>
        Fila de contagens
      </h3>
      {sync.operacoes.length === 0 ? (
        <p>Nenhuma contagem na fila.</p>
      ) : (
        <ul className="contagem__fila" aria-label="Fila de contagens">
          {[...sync.operacoes].reverse().map((o) => (
            <li key={o.chaveOperacao} data-estado={o.estado}>
              <strong>{ROTULO[o.estado]}</strong> · {o.descricao}
              <small> · {formatarDataHora(o.criadoEm)}</small>
              {o.retorno && <div>{o.retorno}</div>}
              {o.erro && <div className="contagem__erro">{o.erro}</div>}
              {(o.estado === 'REJEITADA' || o.estado === 'SEM_PERMISSAO') && (
                <button type="button" onClick={() => void sync.fila.reenfileirar(o.chaveOperacao).then(() => (online ? sync.sincronizar() : undefined))}>
                  Tentar novamente
                </button>
              )}
              {(o.estado === 'REJEITADA' || o.estado === 'SEM_PERMISSAO' || o.estado === 'CONFLITO') && (
                <button type="button" className="botao-perigo" onClick={() => setADescartar(o)}>
                  Descartar
                </button>
              )}
            </li>
          ))}
        </ul>
      )}

      {aDescartar && (
        <Janela titulo="Descartar contagem?" aoFechar={() => setADescartar(null)}>
          <p>
            <strong>{aDescartar.descricao}</strong> · {formatarDataHora(aDescartar.criadoEm)}
          </p>
          <p>A contagem sai da fila e não será enviada. Para registrar este produto, será preciso contar de novo.</p>
          <div className="contagem__confirmar">
            <button type="button" onClick={() => setADescartar(null)}>
              Manter na fila
            </button>
            <button type="button" className="botao-perigo botao-primario" onClick={() => void descartar(aDescartar.chaveOperacao)}>
              Descartar contagem
            </button>
          </div>
        </Janela>
      )}
    </section>
  );
}
