import { ErroApi, type FiltroAuditoria, type PerfilDaLoja, type PermissaoDescrita, type RegistroAuditoria, type UsuarioDaLoja } from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Auditoria } from './Auditoria';

export interface ServicoGestaoAcesso {
  permissoes: () => Promise<PermissaoDescrita[]>;
  usuarios: () => Promise<UsuarioDaLoja[]>;
  vincular: (u: { nome?: string; email: string; senhaInicial?: string; perfilId: string }) => Promise<UsuarioDaLoja>;
  alterarPerfil: (usuarioId: string, perfilId: string) => Promise<UsuarioDaLoja>;
  revogar: (usuarioId: string) => Promise<void>;
  perfis: () => Promise<PerfilDaLoja[]>;
  criarPerfil: (p: { nome: string; permissoes: string[] }) => Promise<PerfilDaLoja>;
  atualizarPerfil: (id: string, p: { nome: string; permissoes: string[] }) => Promise<PerfilDaLoja>;
  auditoria?: (filtro?: FiltroAuditoria) => Promise<RegistroAuditoria[]>;
}

const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');

/**
 * Usuários, perfis e permissões da loja (AUTH-01). Usuários exigem USUARIO_GERENCIAR e perfis, PERFIL_GERENCIAR; a
 * tela só mostra o que o perfil do operador permite e a API continua decidindo (só concede permissão que o próprio
 * operador tem e nunca deixa a loja sem administrador). Exige conexão.
 */
export function Gestao({ servico, podeUsuarios, podePerfis, podeAuditoria = false, usuarioAtualId }: { servico: ServicoGestaoAcesso; podeUsuarios: boolean; podePerfis: boolean; podeAuditoria?: boolean; usuarioAtualId?: string }) {
  const verAuditoria = podeAuditoria && servico.auditoria !== undefined;
  const [parte, setParte] = useState<'usuarios' | 'perfis' | 'auditoria'>(podeUsuarios ? 'usuarios' : podePerfis ? 'perfis' : 'auditoria');
  return (
    <section className="gestao" aria-label="Acesso">
      <h2>Acesso</h2>
      <div role="tablist" aria-label="Gestão de acesso" className="gestao__barra">
        {podeUsuarios && (
          <button role="tab" type="button" aria-selected={parte === 'usuarios'} onClick={() => setParte('usuarios')}>
            Usuários
          </button>
        )}
        {podePerfis && (
          <button role="tab" type="button" aria-selected={parte === 'perfis'} onClick={() => setParte('perfis')}>
            Perfis e permissões
          </button>
        )}
        {verAuditoria && (
          <button role="tab" type="button" aria-selected={parte === 'auditoria'} onClick={() => setParte('auditoria')}>
            Auditoria
          </button>
        )}
      </div>
      {parte === 'usuarios' && podeUsuarios && <Usuarios servico={servico} podePerfis={podePerfis} usuarioAtualId={usuarioAtualId} />}
      {parte === 'perfis' && podePerfis && <Perfis servico={servico} />}
      {parte === 'auditoria' && verAuditoria && <Auditoria servico={{ auditoria: servico.auditoria!, ...(podeUsuarios ? { usuarios: servico.usuarios } : {}) }} />}
    </section>
  );
}

function Usuarios({ servico, podePerfis, usuarioAtualId }: { servico: ServicoGestaoAcesso; podePerfis: boolean; usuarioAtualId?: string }) {
  const [usuarios, setUsuarios] = useState<UsuarioDaLoja[] | null>(null);
  const [perfis, setPerfis] = useState<PerfilDaLoja[]>([]);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [revogando, setRevogando] = useState<string | null>(null);
  const [nome, setNome] = useState('');
  const [email, setEmail] = useState('');
  const [senha, setSenha] = useState('');
  const [perfilNovo, setPerfilNovo] = useState('');
  const [ocupado, setOcupado] = useState(false);

  const carregar = useCallback(() => {
    servico.usuarios().then(
      (u) => {
        setUsuarios(u);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(carregar, [carregar]);
  useEffect(() => {
    if (!podePerfis) return;
    servico.perfis().then((p) => {
      setPerfis(p);
      setPerfilNovo((atual) => atual || p[0]?.id || '');
    }, () => undefined);
  }, [servico, podePerfis]);

  async function executar(acao: () => Promise<unknown>, texto: string) {
    setErro(null);
    setOk(null);
    setOcupado(true);
    try {
      await acao();
      setOk(texto);
      carregar();
      return true;
    } catch (falha) {
      setErro(mensagem(falha));
      return false;
    } finally {
      setOcupado(false);
    }
  }

  async function vincular(e: FormEvent) {
    e.preventDefault();
    if (!email.trim()) return setErro('Informe o e-mail.');
    if (!perfilNovo) return setErro('Escolha o perfil.');
    if (senha && (senha.length < 10 || senha.length > 72)) return setErro('A senha inicial deve ter de 10 a 72 caracteres.');
    const feito = await executar(
      () => servico.vincular({ ...(nome.trim() ? { nome: nome.trim() } : {}), email: email.trim(), ...(senha ? { senhaInicial: senha } : {}), perfilId: perfilNovo }),
      `Usuário ${email.trim()} vinculado à loja.`,
    );
    if (feito) {
      setNome('');
      setEmail('');
      setSenha('');
    }
  }

  return (
    <div>
      {ok && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      {usuarios === null ? (
        <p>Carregando usuários…</p>
      ) : (
        <div className="gestao__rolagem">
        <table className="gestao__tabela">
          <thead>
            <tr>
              <th scope="col">Usuário</th>
              <th scope="col">Perfil</th>
              <th scope="col">Situação</th>
              <th scope="col">Ações</th>
            </tr>
          </thead>
          <tbody>
            {usuarios.map((u) => (
              <tr key={u.id}>
                <td>
                  <strong>{u.nome ?? '—'}</strong>
                  <br />
                  <span className="gestao__suave">{u.email}</span>
                </td>
                <td>
                  {podePerfis && perfis.length > 0 && u.ativo ? (
                    <select
                      aria-label={`Perfil de ${u.email}`}
                      value={u.perfilId}
                      disabled={ocupado}
                      onChange={(e) => void executar(() => servico.alterarPerfil(u.id, e.target.value), `Perfil de ${u.email} alterado.`)}
                    >
                      {perfis.map((p) => (
                        <option key={p.id} value={p.id}>
                          {p.nome}
                        </option>
                      ))}
                    </select>
                  ) : (
                    u.perfilNome
                  )}
                </td>
                <td>{u.ativo ? '✔ Ativo' : '⏸ Acesso revogado'}</td>
                <td>
                  {u.ativo &&
                    (revogando === u.id ? (
                      <>
                        <button
                          type="button"
                          disabled={ocupado}
                          onClick={() => {
                            setRevogando(null);
                            void executar(() => servico.revogar(u.id), `Acesso de ${u.email} revogado e sessões encerradas.`);
                          }}
                        >
                          Confirmar revogação de {u.email}
                        </button>{' '}
                        <button type="button" onClick={() => setRevogando(null)}>
                          Cancelar
                        </button>
                      </>
                    ) : (
                      <button type="button" disabled={ocupado} onClick={() => setRevogando(u.id)} aria-label={`Revogar acesso de ${u.email}`}>
                        {u.id === usuarioAtualId ? 'Revogar meu acesso' : 'Revogar acesso'}
                      </button>
                    ))}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        </div>
      )}

      <form className="gestao__form" onSubmit={(e) => void vincular(e)} aria-label="Novo usuário">
        <h3>Novo usuário</h3>
        {!podePerfis && <p className="estado estado--alerta">⚠ Seu perfil não consulta perfis: não é possível escolher o perfil do novo usuário.</p>}
        <label>
          Nome
          <input value={nome} onChange={(e) => setNome(e.target.value)} maxLength={120} autoComplete="off" />
        </label>
        <label>
          E-mail
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} maxLength={254} autoComplete="off" />
        </label>
        <label>
          Senha inicial (10 a 72 caracteres; deixe em branco se o usuário já existe)
          <input type="password" value={senha} onChange={(e) => setSenha(e.target.value)} maxLength={72} autoComplete="new-password" />
        </label>
        <label>
          Perfil
          <select value={perfilNovo} onChange={(e) => setPerfilNovo(e.target.value)} disabled={perfis.length === 0}>
            {perfis.map((p) => (
              <option key={p.id} value={p.id}>
                {p.nome}
              </option>
            ))}
          </select>
        </label>
        <button type="submit" disabled={ocupado || perfis.length === 0}>
          Cadastrar usuário
        </button>
      </form>
    </div>
  );
}

function Perfis({ servico }: { servico: ServicoGestaoAcesso }) {
  const [perfis, setPerfis] = useState<PerfilDaLoja[] | null>(null);
  const [catalogo, setCatalogo] = useState<PermissaoDescrita[]>([]);
  const [escolhido, setEscolhido] = useState<PerfilDaLoja | 'novo' | null>(null);
  const [nome, setNome] = useState('');
  const [marcadas, setMarcadas] = useState<Set<string>>(new Set());
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);

  const carregar = useCallback(() => {
    servico.perfis().then(
      (p) => {
        setPerfis(p);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(carregar, [carregar]);
  useEffect(() => {
    servico.permissoes().then(setCatalogo, (e) => setErro(mensagem(e)));
  }, [servico]);

  function abrir(p: PerfilDaLoja | 'novo') {
    setEscolhido(p);
    setNome(p === 'novo' ? '' : p.nome);
    setMarcadas(new Set(p === 'novo' ? [] : p.permissoes));
    setErro(null);
    setOk(null);
  }
  function alternar(codigo: string) {
    const novo = new Set(marcadas);
    if (novo.has(codigo)) novo.delete(codigo);
    else novo.add(codigo);
    setMarcadas(novo);
  }

  async function salvar(e: FormEvent) {
    e.preventDefault();
    if (!escolhido) return;
    if (!nome.trim()) return setErro('Informe o nome do perfil.');
    const corpo = { nome: nome.trim(), permissoes: catalogo.map((c) => c.codigo).filter((c) => marcadas.has(c)) };
    setErro(null);
    setOcupado(true);
    try {
      const salvo = escolhido === 'novo' ? await servico.criarPerfil(corpo) : await servico.atualizarPerfil(escolhido.id, corpo);
      setOk(`Perfil ${salvo.nome} ${escolhido === 'novo' ? 'criado' : 'atualizado'}.`);
      setEscolhido(salvo);
      carregar();
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setOcupado(false);
    }
  }

  const matriz = <MatrizPermissoes perfis={perfis} catalogo={catalogo} />;
  const protegido = escolhido !== null && escolhido !== 'novo' && escolhido.protegido;

  return (
    <div className="gestao__duas">
      <div>
        {ok && (
          <p role="status" aria-live="polite" className="estado estado--ok">
            ✔ {ok}
          </p>
        )}
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <button type="button" onClick={() => abrir('novo')}>
          Novo perfil
        </button>
        {perfis === null ? (
          <p>Carregando perfis…</p>
        ) : (
          <ul className="gestao__lista">
            {perfis.map((p) => (
              <li key={p.id}>
                <button type="button" className="gestao__link" onClick={() => abrir(p)}>
                  {p.nome}
                </button>{' '}
                · {p.permissoes.length} permissões{p.protegido ? ' · 🔒 protegido' : ''}
              </li>
            ))}
          </ul>
        )}
      </div>
      <div>
        {escolhido && (
          <form className="gestao__form" onSubmit={(e) => void salvar(e)} aria-label="Perfil">
            <h3>{escolhido === 'novo' ? 'Novo perfil' : escolhido.nome}</h3>
            {protegido && <p className="estado estado--alerta">⚠ O perfil Administrador é protegido e não pode ser alterado.</p>}
            <label>
              Nome
              <input value={nome} onChange={(e) => setNome(e.target.value)} maxLength={60} disabled={protegido} autoComplete="off" />
            </label>
            <fieldset disabled={protegido}>
              <legend>Permissões</legend>
              {catalogo.map((c) => (
                <label key={c.codigo} className="gestao__marca">
                  <input type="checkbox" checked={marcadas.has(c.codigo)} onChange={() => alternar(c.codigo)} />
                  <span>
                    <strong>{c.codigo}</strong> · {c.descricao}
                  </span>
                </label>
              ))}
            </fieldset>
            {!protegido && (
              <button type="submit" disabled={ocupado}>
                {escolhido === 'novo' ? 'Criar perfil' : 'Salvar perfil'}
              </button>
            )}
          </form>
        )}
      </div>
      {matriz}
    </div>
  );
}

const MODULOS_PERMISSAO: Record<string, string> = {
  USUARIO: 'Usuários', PERFIL: 'Perfis', AUDITORIA: 'Auditoria', AJUSTE: 'Estoque', ESTOQUE: 'Estoque', CONTAGEM: 'Estoque', DESCONTO: 'PDV', ESTORNO: 'PDV', PDV: 'PDV',
  CATALOGO: 'Catálogo', CAIXA: 'Caixa', RELATORIO: 'Relatórios', LOJA: 'Loja', ALCADA: 'Loja', COMPRA: 'Compras', CONCILIACAO: 'Financeiro', FINANCEIRO: 'Financeiro',
  FECHAMENTO: 'Financeiro', RECEBIVEL: 'Financeiro', CLIENTE: 'Clientes', PRIVACIDADE: 'Privacidade',
};
export const moduloDaPermissao = (codigo: string): string => MODULOS_PERMISSAO[codigo.split('_')[0] ?? ''] ?? 'Outros';

/** Visão somente leitura: cada permissão (módulo e ação) contra cada perfil da loja, com texto além do símbolo. */
function MatrizPermissoes({ perfis, catalogo }: { perfis: PerfilDaLoja[] | null; catalogo: PermissaoDescrita[] }) {
  if (!perfis || catalogo.length === 0) return null;
  const ordenado = [...catalogo].sort((a, b) => moduloDaPermissao(a.codigo).localeCompare(moduloDaPermissao(b.codigo), 'pt-BR') || a.codigo.localeCompare(b.codigo));
  return (
    <section className="gestao__rolagem" aria-label="Matriz de permissões" style={{ gridColumn: '1 / -1' }}>
      <h3>Matriz de permissões por módulo e ação</h3>
      <table className="gestao__tabela">
        <thead>
          <tr>
            <th scope="col">Módulo</th>
            <th scope="col">Ação</th>
            {perfis.map((p) => (
              <th key={p.id} scope="col">
                {p.nome}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {ordenado.map((c) => (
            <tr key={c.codigo}>
              <td>{moduloDaPermissao(c.codigo)}</td>
              <th scope="row" title={c.descricao}>
                {c.codigo}
              </th>
              {perfis.map((p) => (
                <td key={p.id}>{p.permissoes.includes(c.codigo) ? '✔ Sim' : '— Não'}</td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
