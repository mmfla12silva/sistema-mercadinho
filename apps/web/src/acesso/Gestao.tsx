import { ErroApi, type FiltroAuditoria, type PerfilDaLoja, type PermissaoDescrita, type RegistroAuditoria, type UsuarioDaLoja } from '@mercadinho/contracts';
import { coresDoTexto } from '../layout/cores';
import { Janela } from '../layout/Janela';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Auditoria } from './Auditoria';

export interface ServicoGestaoAcesso {
  permissoes: () => Promise<PermissaoDescrita[]>;
  usuarios: () => Promise<UsuarioDaLoja[]>;
  vincular: (u: { nome?: string; email: string; senhaInicial?: string; perfilId: string }) => Promise<UsuarioDaLoja>;
  alterarPerfil: (usuarioId: string, perfilId: string) => Promise<UsuarioDaLoja>;
  revogar: (usuarioId: string) => Promise<void>;
  redefinirSenha?: (usuarioId: string, novaSenha: string) => Promise<void>;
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
  const [novoAberto, setNovoAberto] = useState(false);
  const [redefinindo, setRedefinindo] = useState<UsuarioDaLoja | null>(null);
  const [novaSenha, setNovaSenha] = useState('');
  const [confirmacao, setConfirmacao] = useState('');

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
      setNovoAberto(false);
      setNome('');
      setEmail('');
      setSenha('');
    }
  }

  function abrirRedefinicao(u: UsuarioDaLoja | null) {
    setOk(null);
    setErro(null);
    setNovaSenha('');
    setConfirmacao('');
    setRedefinindo(u);
  }

  async function redefinir(e: FormEvent) {
    e.preventDefault();
    if (!redefinindo || !servico.redefinirSenha) return;
    if (novaSenha.length < 10 || novaSenha.length > 72) return setErro('A nova senha deve ter de 10 a 72 caracteres.');
    if (novaSenha !== confirmacao) return setErro('A confirmação não confere com a nova senha.');
    const { id, email: alvo } = redefinindo;
    const feito = await executar(() => servico.redefinirSenha!(id, novaSenha), `Senha de ${alvo} redefinida e sessões encerradas.`);
    if (feito) {
      setRedefinindo(null);
      setNovaSenha('');
      setConfirmacao('');
    }
  }

  return (
    <div>
      {ok && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && !novoAberto && !redefinindo && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__barra">
        <button type="button" onClick={() => { setOk(null); setErro(null); setNovoAberto(true); }}>
          + Novo usuário
        </button>
      </div>
      {usuarios === null ? (
        <p>Carregando usuários…</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de usuários">
          {usuarios.map((u) => (
            <li key={u.id}>
              <div className="gestao__cartao--fixo">
                <span className="gestao__foto gestao__foto--pessoa" aria-hidden="true" style={coresDoTexto(u.nome ?? u.email)}>
                  {(u.nome ?? u.email).trim().charAt(0).toUpperCase()}
                </span>
                <strong>{u.nome ?? '—'}</strong>
                <span className="gestao__sku">{u.email}</span>
                <span className="gestao__etiqueta">{u.perfilNome}</span>
                <span className={u.ativo ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{u.ativo ? '✔ Ativo' : '⏸ Acesso revogado'}</span>
                {u.ativo && (
                  <div className="gestao__acoes-cartao">
                    {podePerfis && perfis.length > 0 && (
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
                    )}
                    {servico.redefinirSenha && u.id !== usuarioAtualId && (
                      <button type="button" disabled={ocupado} onClick={() => abrirRedefinicao(u)} aria-label={`Redefinir senha de ${u.email}`}>
                        Redefinir senha
                      </button>
                    )}
                    {revogando === u.id ? (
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
                        </button>
                        <button type="button" onClick={() => setRevogando(null)}>
                          Cancelar
                        </button>
                      </>
                    ) : (
                      <button type="button" disabled={ocupado} onClick={() => setRevogando(u.id)} aria-label={`Revogar acesso de ${u.email}`}>
                        {u.id === usuarioAtualId ? 'Revogar meu acesso' : 'Revogar acesso'}
                      </button>
                    )}
                  </div>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}

      {redefinindo && (
        <Janela titulo={`Redefinir senha de ${redefinindo.email}`} aoFechar={() => abrirRedefinicao(null)}>
          <form className="gestao__form" onSubmit={(e) => void redefinir(e)} aria-label="Redefinir senha">
            <p className="gestao__dica">As sessões abertas desse usuário são encerradas. Entregue a senha a ele e peça que a troque em “Minha senha”.</p>
            {erro && (
              <p role="alert" className="estado estado--erro">
                ✖ {erro}
              </p>
            )}
            <label>
              Nova senha (10 a 72 caracteres)
              <input type="password" value={novaSenha} onChange={(e) => setNovaSenha(e.target.value)} maxLength={72} autoComplete="new-password" />
            </label>
            <label>
              Confirme a nova senha
              <input type="password" value={confirmacao} onChange={(e) => setConfirmacao(e.target.value)} maxLength={72} autoComplete="new-password" />
            </label>
            <button type="submit" disabled={ocupado}>
              Redefinir
            </button>
          </form>
        </Janela>
      )}

      {novoAberto && (
        <Janela titulo="Novo usuário" aoFechar={() => setNovoAberto(false)}>
          <form className="gestao__form" onSubmit={(e) => void vincular(e)} aria-label="Novo usuário">
            {!podePerfis && <p className="estado estado--alerta">⚠ Seu perfil não consulta perfis: não é possível escolher o perfil do novo usuário.</p>}
            {erro && (
              <p role="alert" className="estado estado--erro">
                ✖ {erro}
              </p>
            )}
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
        </Janela>
      )}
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
        <div className="gestao__barra">
          <button type="button" onClick={() => abrir('novo')}>
            Novo perfil
          </button>
        </div>
        {perfis === null ? (
          <p>Carregando perfis…</p>
        ) : (
          <ul className="gestao__cartoes" aria-label="Lista de perfis">
            {perfis.map((p) => (
              <li key={p.id}>
                <div className="gestao__cartao--fixo gestao__cartao--perfil" data-selecionado={escolhido !== null && escolhido !== 'novo' && escolhido.id === p.id ? 'true' : undefined}>
                  <span className="gestao__foto gestao__foto--pessoa" aria-hidden="true" style={coresDoTexto(p.nome)}>
                    {p.nome.trim().charAt(0).toUpperCase()}
                  </span>
                  <button type="button" className="gestao__link gestao__cartao-nome" onClick={() => abrir(p)}>
                    {p.nome}
                  </button>
                  <span className="gestao__etiqueta">{p.permissoes.length === 1 ? '1 permissão' : `${p.permissoes.length} permissões`}</span>
                  {p.protegido && <span className="gestao__etiqueta">🔒 Protegido</span>}
                </div>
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
