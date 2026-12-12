import {
  clienteCaixa,
  clienteCatalogo,
  consultarSaude,
  entrar,
  temPermissao,
  type LoginResposta,
  type SaudeResposta,
  type TurnoCaixa,
} from '@mercadinho/contracts';
import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { Contagem } from './estoque/Contagem';
import { InstalarApp } from './offline/InstalarApp';
import { armazenamentoNavegador } from './offline/armazenamento';
import { catalogoComReserva } from './offline/catalogo';
import { useConexao } from './offline/conexao';
import { lerRascunhoCarrinho, salvarRascunhoCarrinho } from './offline/rascunho';
import { useSincronizacao } from './offline/sincronizacao';
import { Pdv } from './pdv/Pdv';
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
 * Entrada provisória até AUTH-02 (#44) trazer login e sessão completos nos canais: pede e-mail e senha,
 * guarda o token só em memória e entrega a sessão ao PDV.
 */
function EntradaProvisoria({ aoEntrar }: { aoEntrar: (login: LoginResposta) => void }) {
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
    clienteCaixa(sessao.loja.id, token, API_URL)
      .turnos({ status: 'ABERTO', operadorId: sessao.usuario.id })
      .then((turnos) => ativo && setTurno(turnos[0] ?? null))
      .catch(() => ativo && setTurno(null));
    return () => {
      ativo = false;
    };
  }, [sessao.loja.id, sessao.usuario.id, token, online]);

  if (!temPermissao(sessao, 'PDV_OPERAR')) {
    return (
      <p role="alert" className="estado estado--erro">
        ✖ O perfil {sessao.perfil.nome} não pode operar o PDV.
      </p>
    );
  }
  if (!rascunho) return <p>Carregando carrinho…</p>;
  return (
    <Pdv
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

type Aba = 'pdv' | 'contagem';

/** Área autenticada: abas por permissão, sincronização do aparelho e avisos de conexão. */
function AreaLogada({ login, online, aoFalharRede, aoSair }: { login: LoginResposta; online: boolean; aoFalharRede: () => void; aoSair: () => void }) {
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
      {sync?.sessaoInvalida && (
        <p role="alert" className="estado estado--erro">
          ✖ {sync.aviso}{' '}
          <button type="button" onClick={aoSair}>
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
        {podeContar && (
          <button type="button" aria-pressed={aba === 'contagem'} onClick={() => setAba('contagem')}>
            Contagem{sync && sync.pendentes + sync.comProblema > 0 ? ` (${sync.pendentes + sync.comProblema})` : ''}
          </button>
        )}
      </nav>
      {aba === 'pdv' && <TelaPdv login={login} online={online} catalogo={catalogo} catalogoLocalEm={online ? undefined : usouLocalEm} />}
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
  const { online, informarFalhaDeRede } = useConexao(buscarSaude);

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
        <AreaLogada login={login} online={online} aoFalharRede={informarFalhaDeRede} aoSair={() => setLogin(null)} />
      ) : (
        <EntradaProvisoria aoEntrar={setLogin} />
      )}
    </main>
  );
}
