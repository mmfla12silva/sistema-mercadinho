import {
  clienteCaixa,
  clienteCatalogo,
  clienteVendas,
  consultarSaude,
  consultarSessao,
  entrar,
  ErroApi,
  sair,
  temPermissao,
  type LoginResposta,
  type SaudeResposta,
  type TurnoCaixa,
  type VendaRegistrada,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { Contagem } from './estoque/Contagem';
import { InstalarApp } from './offline/InstalarApp';
import { armazenamentoNavegador } from './offline/armazenamento';
import { catalogoComReserva } from './offline/catalogo';
import { useConexao } from './offline/conexao';
import { lerRascunhoCarrinho, salvarRascunhoCarrinho } from './offline/rascunho';
import { useSincronizacao } from './offline/sincronizacao';
import { Pdv, type ImpressaoPdv, type ServicoVendasPdv } from './pdv/Pdv';
import { Perifericos } from './pdv/Perifericos';
import { AbrirTurno, FecharTurno } from './pdv/Turno';
import type { Carrinho } from './pdv/carrinho';

type Estado =
  | { tipo: 'carregando' }
  | { tipo: 'ok'; saude: SaudeResposta }
  | { tipo: 'erro'; mensagem: string };

const API_URL = import.meta.env.VITE_API_URL ?? '';
const armazenamento = armazenamentoNavegador();

/** No Desktop a consulta passa pelo IPC do preload; na Web usa fetch. */
export function buscarSaude(): Promise<SaudeResposta> {
  return window.mercadinho ? window.mercadinho.consultarSaude() : consultarSaude(API_URL);
}

/**
 * Entrada provisória até AUTH-02 (#44) trazer login e sessão completos nos canais: pede e-mail e senha
 * e entrega a sessão ao PDV. O token fica em memória; no Desktop, também cifrado pelo sistema (ver App).
 */
function EntradaProvisoria({ aoEntrar, aviso }: { aoEntrar: (login: LoginResposta) => void; aviso: string | null }) {
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const dados = new FormData(e.currentTarget);
    setEnviando(true);
    setErro(null);
    try {
      aoEntrar(await entrar({ email: String(dados.get('email')), senha: String(dados.get('senha')) }, API_URL));
    } catch (falha) {
      setErro(falha instanceof Error ? falha.message : 'Falha desconhecida');
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form onSubmit={enviar} className="entrada">
      <h2>Entrar</h2>
      {aviso && (
        <p role="status" className="estado estado--alerta">
          {aviso}
        </p>
      )}
      <label>
        E-mail
        <input name="email" type="email" autoComplete="username" required />
      </label>
      <label>
        Senha
        <input name="senha" type="password" autoComplete="current-password" required />
      </label>
      <button type="submit" disabled={enviando}>
        Entrar
      </button>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
    </form>
  );
}

function TelaPdv({ login, online, catalogo, catalogoLocalEm }: {
  login: LoginResposta;
  online: boolean;
  catalogo: ReturnType<typeof clienteCatalogo>;
  catalogoLocalEm?: string;
}) {
  const { sessao, token } = login;
  const escopo = useMemo(() => ({ lojaId: sessao.loja.id, usuarioId: sessao.usuario.id }), [sessao.loja.id, sessao.usuario.id]);
  const [turno, setTurno] = useState<TurnoCaixa | null | undefined>(undefined);
  const [inicial, setInicial] = useState<Carrinho | null | undefined>(undefined);
  const [fechando, setFechando] = useState(false);
  const caixa = useMemo(() => clienteCaixa(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const vendas = useMemo<ServicoVendasPdv>(() => {
    const c = clienteVendas(sessao.loja.id, token, API_URL);
    return {
      finalizar: (v) => c.finalizar(v),
      localizarPorReferencia: (r) => c.localizarPorReferencia(r),
      ultimaDoTurno: async (turnoId) => (await c.vendas({ turnoId })).reduce<VendaRegistrada | null>((a, v) => (!a || v.numero > a.numero ? v : a), null),
    };
  }, [sessao.loja.id, token]);
  // No Desktop, imprimir e ler a balança passam pelo IPC; na Web não há periféricos.
  const periferico = window.mercadinho?.perifericos;
  const impressao = useMemo<ImpressaoPdv | undefined>(
    () => (periferico ? { imprimir: (comprovante, o) => periferico.imprimirComprovante({ comprovante, ...o }) } : undefined),
    [periferico],
  );

  // O rascunho do carrinho é restaurado antes do PDV abrir e regravado a cada mudança.
  useEffect(() => {
    let ativo = true;
    lerRascunhoCarrinho(armazenamento, escopo)
      .catch(() => null)
      .then((c) => ativo && setInicial(c));
    return () => {
      ativo = false;
    };
  }, [escopo]);
  const rascunho = useMemo(
    () => (inicial === undefined ? undefined : { inicial: inicial ?? { itens: [] }, aoMudar: (c: Carrinho) => void salvarRascunhoCarrinho(armazenamento, escopo, c) }),
    [inicial, escopo],
  );

  useEffect(() => {
    let ativo = true;
    caixa
      .turnos({ status: 'ABERTO', operadorId: sessao.usuario.id })
      .then((turnos) => ativo && setTurno(turnos[0] ?? null))
      .catch(() => ativo && setTurno(null));
    return () => {
      ativo = false;
    };
  }, [caixa, sessao.usuario.id, online]);

  if (!temPermissao(sessao, 'PDV_OPERAR')) {
    return (
      <p role="alert" className="estado estado--erro">
        ✖ O perfil {sessao.perfil.nome} não pode operar o PDV.
      </p>
    );
  }
  if (!rascunho) return <p>Carregando carrinho…</p>;
  const podeCaixa = temPermissao(sessao, 'CAIXA_OPERAR');
  if (turno === null && online && podeCaixa) {
    return (
      <AbrirTurno
        abrir={(a) => caixa.abrirTurno(a)}
        terminalInicial={window.localStorage?.getItem('mercadinho.terminal') ?? 'CAIXA-01'}
        aoAbrir={(t) => {
          window.localStorage?.setItem('mercadinho.terminal', t.terminal);
          setTurno(t);
        }}
      />
    );
  }
  if (fechando && turno) {
    return (
      <FecharTurno
        turno={turno}
        caixa={caixa}
        aoVoltar={() => setFechando(false)}
        aoFechar={() => {
          setFechando(false);
          setTurno(null);
        }}
      />
    );
  }
  return (
    <Pdv
      vendas={turno ? vendas : undefined}
      impressao={impressao}
      pesar={periferico?.lerPeso}
      aoFecharTurno={turno && podeCaixa ? () => setFechando(true) : undefined}
      catalogo={catalogo}
      loja={sessao.loja.nome}
      operador={sessao.usuario.nome}
      turno={turno}
      online={online}
      rascunho={rascunho}
      catalogoLocalEm={catalogoLocalEm}
    />
  );
}

type Aba = 'pdv' | 'contagem' | 'perifericos';
type MotivoEncerramento = 'sair' | 'trocar' | 'expirada';
type Recuperacao = 'verificando' | 'indisponivel' | 'nenhuma';

const AVISO: Record<MotivoEncerramento, string> = {
  sair: 'Sessão encerrada.',
  trocar: 'Informe o próximo operador.',
  expirada: 'Sua sessão expirou ou foi revogada. Entre novamente.',
};

/** Área autenticada: abas por permissão, sincronização do aparelho e avisos de conexão. */
function AreaLogada({ login, online, aoFalharRede, aoEncerrar }: { login: LoginResposta; online: boolean; aoFalharRede: () => void; aoEncerrar: (motivo: MotivoEncerramento) => void }) {
  const { sessao, token } = login;
  const escopo = useMemo(() => ({ lojaId: sessao.loja.id, usuarioId: sessao.usuario.id }), [sessao.loja.id, sessao.usuario.id]);
  const sync = useSincronizacao({ arm: armazenamento, escopo, token, apiUrl: API_URL, online, aoFalharRede });
  const [usouLocalEm, setUsouLocalEm] = useState<string | undefined>();
  const catalogo = useMemo(
    () => catalogoComReserva(clienteCatalogo(sessao.loja.id, token, API_URL), armazenamento, escopo, setUsouLocalEm),
    [sessao.loja.id, token, escopo],
  ) as ReturnType<typeof clienteCatalogo>;
  const podePdv = temPermissao(sessao, 'PDV_OPERAR');
  const podeContar = temPermissao(sessao, 'CONTAGEM_REGISTRAR');
  const [aba, setAba] = useState<Aba>(podePdv ? 'pdv' : 'contagem');

  return (
    <>
      <header className="operador">
        <span>
          Operador: <strong>{sessao.usuario.nome}</strong> · {sessao.loja.nome} · {sessao.perfil.nome}
        </span>
        <button type="button" onClick={() => aoEncerrar('trocar')}>
          Trocar operador
        </button>
        <button type="button" onClick={() => aoEncerrar('sair')}>
          Sair
        </button>
      </header>
      {sync?.sessaoInvalida && (
        <p role="alert" className="estado estado--erro">
          ✖ {sync.aviso}{' '}
          <button type="button" onClick={() => aoEncerrar('expirada')}>
            Entrar de novo
          </button>
        </p>
      )}
      {sync && sync.pendentes + sync.comProblema > 0 && aba !== 'contagem' && (
        <p role="status" className="estado estado--alerta">
          ⏳ {sync.pendentes} contagem(ns) pendente(s) e {sync.comProblema} com problema na fila deste aparelho.
        </p>
      )}
      <nav aria-label="Áreas" className="abas">
        {podePdv && (
          <button type="button" aria-pressed={aba === 'pdv'} onClick={() => setAba('pdv')}>
            PDV
          </button>
        )}
        {podePdv && window.mercadinho && (
          <button type="button" aria-pressed={aba === 'perifericos'} onClick={() => setAba('perifericos')}>
            Periféricos
          </button>
        )}
        {podeContar && (
          <button type="button" aria-pressed={aba === 'contagem'} onClick={() => setAba('contagem')}>
            Contagem{sync && sync.pendentes + sync.comProblema > 0 ? ` (${sync.pendentes + sync.comProblema})` : ''}
          </button>
        )}
      </nav>
      {aba === 'pdv' && <TelaPdv login={login} online={online} catalogo={catalogo} catalogoLocalEm={online ? undefined : usouLocalEm} />}
      {aba === 'perifericos' && window.mercadinho && (
        <Perifericos bridge={window.mercadinho.perifericos} podeTestar={temPermissao(sessao, 'CAIXA_AUTORIZAR')} />
      )}
      {aba === 'contagem' &&
        (podeContar ? (
          sync ? (
            <Contagem catalogo={catalogo} arm={armazenamento} escopo={escopo} online={online} sync={sync} />
          ) : (
            <p>Carregando dados do aparelho…</p>
          )
        ) : (
          <p role="alert" className="estado estado--erro">
            ✖ O perfil {sessao.perfil.nome} não pode registrar contagens.
          </p>
        ))}
    </>
  );
}

export function App() {
  const [estado, setEstado] = useState<Estado>({ tipo: 'carregando' });
  const [login, setLogin] = useState<LoginResposta | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  // No Desktop há uma sessão guardada (cifrada) a recuperar; na Web/PWA o token vive só em memória.
  const [recuperacao, setRecuperacao] = useState<Recuperacao>(window.mercadinho ? 'verificando' : 'nenhuma');
  const { online, informarFalhaDeRede } = useConexao(buscarSaude);

  /**
   * Reabre a sessão guardada só depois de a API confirmá-la: sessão expirada ou revogada (401) é apagada
   * e pede nova entrada; sem rede ou API fora do ar, nenhum acesso é concedido até conseguir verificar.
   */
  const recuperarSessao = useCallback(async () => {
    const cofre = window.mercadinho?.sessao;
    if (!cofre) return setRecuperacao('nenhuma');
    setRecuperacao('verificando');
    const guardada = await cofre.ler().catch(() => null);
    if (!guardada) return setRecuperacao('nenhuma');
    try {
      const sessao = await consultarSessao(guardada.token, API_URL);
      setLogin({ token: guardada.token, expiraEm: guardada.expiraEm, sessao });
      setRecuperacao('nenhuma');
    } catch (falha) {
      if (falha instanceof ErroApi && falha.status === 401) {
        await cofre.limpar().catch(() => undefined);
        setAviso(AVISO.expirada);
        setRecuperacao('nenhuma');
      } else {
        setRecuperacao('indisponivel');
      }
    }
  }, []);

  useEffect(() => {
    void recuperarSessao();
  }, [recuperarSessao]);

  // Ao reconectar, revalida a sessão guardada antes de liberar qualquer operação protegida.
  useEffect(() => {
    if (recuperacao === 'indisponivel' && online) void recuperarSessao();
  }, [recuperacao, online, recuperarSessao]);

  const entrou = useCallback((novo: LoginResposta) => {
    setAviso(null);
    setLogin(novo);
    void window.mercadinho?.sessao.guardar({ token: novo.token, expiraEm: novo.expiraEm }).catch(() => undefined);
  }, []);

  /** Logout, troca de operador e sessão expirada: a tela volta à entrada e o aparelho esquece o token. */
  const encerrar = useCallback(
    async (motivo: MotivoEncerramento) => {
      const anterior = login;
      setLogin(null);
      setAviso(AVISO[motivo]);
      await window.mercadinho?.sessao.limpar().catch(() => undefined);
      // Revoga no servidor; sem rede, a sessão só deixa de valer ao expirar.
      if (anterior) await sair(anterior.token, API_URL).catch(() => undefined);
    },
    [login],
  );

  async function entrarComOutraConta() {
    await window.mercadinho?.sessao.limpar().catch(() => undefined);
    setAviso(null);
    setRecuperacao('nenhuma');
  }

  useEffect(() => {
    let ativo = true;
    buscarSaude()
      .then((saude) => ativo && setEstado({ tipo: 'ok', saude }))
      .catch((e: unknown) => {
        if (!ativo) return;
        informarFalhaDeRede();
        setEstado({ tipo: 'erro', mensagem: e instanceof Error ? e.message : 'Falha desconhecida' });
      });
    return () => {
      ativo = false;
    };
  }, []);

  return (
    <main>
      {!online && (
        <p role="status" className="estado estado--alerta faixa-rede">
          ⚠ Sem conexão. O catálogo salvo e as contagens continuam disponíveis; venda, pagamento, caixa e fiscal só são confirmados com a rede.
        </p>
      )}
      <InstalarApp />
      <section aria-live="polite" className="saude">
        {estado.tipo === 'carregando' && <p>Verificando API…</p>}
        {estado.tipo === 'ok' && (
          <p className={`estado ${estado.saude.status === 'UP' ? 'estado--ok' : 'estado--erro'}`}>
            ✔ API: {estado.saude.status} · Banco: {estado.saude.banco}
          </p>
        )}
        {estado.tipo === 'erro' && <p className="estado estado--erro">✖ API indisponível: {estado.mensagem}</p>}
      </section>
      {login ? (
        <AreaLogada login={login} online={online} aoFalharRede={informarFalhaDeRede} aoEncerrar={(m) => void encerrar(m)} />
      ) : recuperacao === 'verificando' ? (
        <p role="status">Verificando a sessão deste terminal…</p>
      ) : recuperacao === 'indisponivel' ? (
        <section className="entrada" aria-label="Sessão guardada">
          <p role="alert" className="estado estado--alerta">
            ⚠ Não foi possível verificar a sessão deste terminal: sem conexão com a API. Nenhum acesso é liberado até a verificação.
          </p>
          <button type="button" onClick={() => void recuperarSessao()}>
            Tentar novamente
          </button>
          <button type="button" onClick={() => void entrarComOutraConta()}>
            Entrar com outra conta
          </button>
        </section>
      ) : (
        <EntradaProvisoria aoEntrar={entrou} aviso={aviso} />
      )}
    </main>
  );
}
