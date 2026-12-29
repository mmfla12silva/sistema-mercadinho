import { ErroApi } from '@mercadinho/contracts';
import { useState, type FormEvent } from 'react';

export type TrocarSenha = (dados: { senhaAtual: string; novaSenha: string }) => Promise<void>;

/** Troca da própria senha (AUTH-03). Disponível a todo perfil; a API confere a senha atual. Exige conexão. */
export function MinhaSenha({ trocar, online }: { trocar: TrocarSenha; online: boolean }) {
  const [atual, setAtual] = useState('');
  const [nova, setNova] = useState('');
  const [confirmacao, setConfirmacao] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState(false);
  const [ocupado, setOcupado] = useState(false);

  async function salvar(e: FormEvent) {
    e.preventDefault();
    setOk(false);
    if (!atual) return setErro('Informe a senha atual.');
    if (nova.length < 10 || nova.length > 72) return setErro('A nova senha deve ter de 10 a 72 caracteres.');
    if (nova !== confirmacao) return setErro('A confirmação não confere com a nova senha.');
    setErro(null);
    setOcupado(true);
    try {
      await trocar({ senhaAtual: atual, novaSenha: nova });
      setAtual('');
      setNova('');
      setConfirmacao('');
      setOk(true);
    } catch (falha) {
      setErro(falha instanceof ErroApi ? falha.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
    } finally {
      setOcupado(false);
    }
  }

  return (
    <section className="gestao" aria-label="Minha senha">
      <h2>Minha senha</h2>
      {!online && <p className="estado estado--alerta">⚠ A troca de senha precisa de conexão.</p>}
      {ok && (
        <p role="status" className="estado estado--ok">
          ✔ Senha alterada. Suas sessões em outros aparelhos foram encerradas.
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <form className="gestao__form" onSubmit={(e) => void salvar(e)} aria-label="Trocar senha">
        <label>
          Senha atual
          <input type="password" value={atual} onChange={(e) => setAtual(e.target.value)} maxLength={200} autoComplete="current-password" />
        </label>
        <label>
          Nova senha (10 a 72 caracteres)
          <input type="password" value={nova} onChange={(e) => setNova(e.target.value)} maxLength={72} autoComplete="new-password" />
        </label>
        <label>
          Confirme a nova senha
          <input type="password" value={confirmacao} onChange={(e) => setConfirmacao(e.target.value)} maxLength={72} autoComplete="new-password" />
        </label>
        <button type="submit" disabled={ocupado || !online}>
          Trocar senha
        </button>
      </form>
    </section>
  );
}
