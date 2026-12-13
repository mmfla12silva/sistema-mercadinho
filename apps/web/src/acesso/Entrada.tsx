import { classificarFalhaDeAcesso, entrar, type FalhaDeAcesso, type LoginResposta } from '@mercadinho/contracts';
import { useState, type FormEvent } from 'react';

interface Props {
  apiUrl: string;
  /** Resultado do último encerramento (sair, trocar operador, sessão expirada). */
  aviso: string | null;
  /** Conexão com a API conhecida pelo aplicativo; sem ela o primeiro login nem é tentado. */
  online: boolean;
  /** Pede a loja desde o início (troca de loja); sem isso o campo aparece só quando a API o exige. */
  pedirLoja?: boolean;
  aoEntrar: (login: LoginResposta) => void;
}

/**
 * Entrada do Web, da PWA e do Desktop (AUTH-02). A API decide quem entra: aqui só se mostram os estados
 * (carregando, credenciais inválidas, loja obrigatória, sem rede e API fora do ar). O que foi digitado permanece
 * após qualquer falha, exceto a senha em caso de credencial recusada.
 */
export function Entrada({ apiUrl, aviso, online, pedirLoja = false, aoEntrar }: Props) {
  const [email, setEmail] = useState('');
  const [senha, setSenha] = useState('');
  const [lojaId, setLojaId] = useState('');
  const [mostrarLoja, setMostrarLoja] = useState(pedirLoja);
  const [falha, setFalha] = useState<FalhaDeAcesso | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (enviando) return;
    if (!online) {
      setFalha(classificarFalhaDeAcesso(null, { noLogin: true, online: false }));
      return;
    }
    setEnviando(true);
    setFalha(null);
    try {
      const login = await entrar({ email: email.trim(), senha, ...(lojaId.trim() ? { lojaId: lojaId.trim() } : {}) }, apiUrl);
      setSenha('');
      aoEntrar(login);
    } catch (erro) {
      const f = classificarFalhaDeAcesso(erro, { noLogin: true });
      if (f.tipo === 'loja-obrigatoria' || f.tipo === 'sem-acesso') setMostrarLoja(true);
      if (f.tipo === 'credenciais') setSenha('');
      setFalha(f);
    } finally {
      setEnviando(false);
    }
  }

  const semRede = !online || falha?.tipo === 'offline';

  return (
    <form onSubmit={enviar} className="entrada" aria-busy={enviando}>
      <h2>Entrar</h2>
      {aviso && (
        <p role="status" className="estado estado--alerta">
          {aviso}
        </p>
      )}
      {semRede && (
        <p role="status" className="estado estado--alerta">
          ⚠ Sem conexão com a API. O primeiro acesso exige conexão; nenhum acesso é liberado sem verificar as credenciais.
        </p>
      )}
      <label>
        E-mail
        <input name="email" type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} />
      </label>
      <label>
        Senha
        <input name="senha" type="password" autoComplete="current-password" required value={senha} onChange={(e) => setSenha(e.target.value)} />
      </label>
      {mostrarLoja && (
        <label>
          Código da loja
          <input name="lojaId" autoComplete="off" autoCapitalize="none" spellCheck={false} required value={lojaId} onChange={(e) => setLojaId(e.target.value)} />
        </label>
      )}
      <button type="submit" disabled={enviando}>
        {enviando ? 'Entrando…' : falha?.podeTentarDeNovo ? 'Tentar novamente' : 'Entrar'}
      </button>
      {falha && (
        <p role="alert" className="estado estado--erro">
          ✖ {falha.mensagem}
        </p>
      )}
    </form>
  );
}
