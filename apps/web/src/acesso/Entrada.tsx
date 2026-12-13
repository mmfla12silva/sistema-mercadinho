import { classificarFalhaDeAcesso, ehFalhaDeRedeDeAcesso, entrar, type FalhaDeAcesso, type LoginResposta, type LojaOpcao } from '@mercadinho/contracts';
import { useState, type FormEvent } from 'react';
import { Marca } from '../layout/Marca';

interface Props {
  apiUrl: string;
  /** Resultado do último encerramento (sair, trocar operador, sessão expirada). */
  aviso: string | null;
  /** Conexão com a API conhecida pelo aplicativo; sem ela o primeiro login nem é tentado. */
  online: boolean;
  aoEntrar: (login: LoginResposta) => void;
}

/**
 * Entrada do Web, da PWA e do Desktop (AUTH-02). A API decide quem entra: aqui só se mostram os estados
 * (carregando, credenciais inválidas, loja obrigatória, sem rede e API fora do ar). O que foi digitado permanece
 * após qualquer falha, exceto a senha em caso de credencial recusada.
 */
export function Entrada({ apiUrl, aviso, online, aoEntrar }: Props) {
  const [email, setEmail] = useState('');
  const [senha, setSenha] = useState('');
  const [lojaId, setLojaId] = useState('');
  const [mostrarLoja, setMostrarLoja] = useState(false);
  const [opcoesLoja, setOpcoesLoja] = useState<LojaOpcao[]>([]);
  const [falha, setFalha] = useState<FalhaDeAcesso | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (enviando) return;
    setEnviando(true);
    setFalha(null);
    try {
      const login = await entrar({ email: email.trim(), senha, ...(lojaId.trim() ? { lojaId: lojaId.trim() } : {}) }, apiUrl);
      setSenha('');
      aoEntrar(login);
    } catch (erro) {
      // O estado de conexão do aplicativo é uma sonda periódica e pode estar defasado: a tentativa sempre é feita, e a
      // falha de transporte é que decide se é falta de rede (sem rede) ou API fora do ar.
      const f = classificarFalhaDeAcesso(erro, { noLogin: true, online: ehFalhaDeRedeDeAcesso(erro) && !online ? false : undefined });
      if (f.tipo === 'loja-obrigatoria' || f.tipo === 'sem-acesso') setMostrarLoja(true);
      if (f.lojas?.length) {
        setOpcoesLoja(f.lojas);
        setLojaId('');
      }
      if (f.tipo === 'credenciais') setSenha('');
      setFalha(f);
    } finally {
      setEnviando(false);
    }
  }

  const semRede = !online || falha?.tipo === 'offline';

  return (
    <form onSubmit={enviar} className="entrada" aria-busy={enviando}>
      <Marca variante="completa" />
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
      {mostrarLoja && opcoesLoja.length > 0 && (
        <label>
          Loja
          <select name="lojaId" required value={lojaId} onChange={(e) => setLojaId(e.target.value)}>
            <option value="">Escolha a loja…</option>
            {opcoesLoja.map((l) => (
              <option key={l.id} value={l.id}>
                {l.nome}
              </option>
            ))}
          </select>
        </label>
      )}
      {mostrarLoja && opcoesLoja.length === 0 && (
        <label>
          Código da loja
          <input name="lojaId" autoComplete="off" autoCapitalize="none" spellCheck={false} required value={lojaId} onChange={(e) => setLojaId(e.target.value)} />
        </label>
      )}
      <button type="submit" className="botao-primario" disabled={enviando}>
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
