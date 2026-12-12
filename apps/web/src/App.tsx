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
import { Pdv } from './pdv/Pdv';

type Estado =
  | { tipo: 'carregando' }
  | { tipo: 'ok'; saude: SaudeResposta }
  | { tipo: 'erro'; mensagem: string };

const API_URL = import.meta.env.VITE_API_URL ?? '';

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

function TelaPdv({ login }: { login: LoginResposta }) {
  const { sessao, token } = login;
  const catalogo = useMemo(() => clienteCatalogo(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const [turno, setTurno] = useState<TurnoCaixa | null | undefined>(undefined);

  useEffect(() => {
    let ativo = true;
    clienteCaixa(sessao.loja.id, token, API_URL)
      .turnos({ status: 'ABERTO', operadorId: sessao.usuario.id })
      .then((turnos) => ativo && setTurno(turnos[0] ?? null))
      .catch(() => ativo && setTurno(null));
    return () => {
      ativo = false;
    };
  }, [sessao.loja.id, sessao.usuario.id, token]);

  if (!temPermissao(sessao, 'PDV_OPERAR')) {
    return (
      <p role="alert" className="estado estado--erro">
        ✖ O perfil {sessao.perfil.nome} não pode operar o PDV.
      </p>
    );
  }
  return <Pdv catalogo={catalogo} loja={sessao.loja.nome} operador={sessao.usuario.nome} turno={turno} />;
}

export function App() {
  const [estado, setEstado] = useState<Estado>({ tipo: 'carregando' });
  const [login, setLogin] = useState<LoginResposta | null>(null);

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
      <section aria-live="polite" className="saude">
        {estado.tipo === 'carregando' && <p>Verificando API…</p>}
        {estado.tipo === 'ok' && (
          <p className={`estado ${estado.saude.status === 'UP' ? 'estado--ok' : 'estado--erro'}`}>
            ✔ API: {estado.saude.status} · Banco: {estado.saude.banco}
          </p>
        )}
        {estado.tipo === 'erro' && <p className="estado estado--erro">✖ API indisponível: {estado.mensagem}</p>}
      </section>
      {login ? <TelaPdv login={login} /> : <EntradaProvisoria aoEntrar={setLogin} />}
    </main>
  );
}
