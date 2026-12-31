import {
  ErroApi,
  type Cliente,
  type DadosDoTitular,
  type DiagnosticoSuporte,
  type NovaPoliticaPrivacidade,
  type OperadorRevogado,
  type PoliticaPrivacidade,
  type ResultadoDescarte,
  type SolicitacaoTitular,
  type StatusSolicitacaoTitular,
  type TipoSolicitacaoTitular,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { hojeNaLoja } from '../loja/hoje';
import { Janela } from '../layout/Janela';
import { buscarTodas } from '../layout/listaPaginada';

/** Operações usadas pela tela (`clientePrivacidade` e a busca de `clienteClientes`). */
export interface ServicoPrivacidade {
  solicitacoes: (status?: StatusSolicitacaoTitular) => Promise<SolicitacaoTitular[]>;
  abrirSolicitacao: (pedido: { clienteId: string; tipo: TipoSolicitacaoTitular; descricao?: string }) => Promise<SolicitacaoTitular>;
  resolverSolicitacao: (id: string, decisao: 'ATENDIDA' | 'NEGADA', resolucao: string) => Promise<SolicitacaoTitular>;
  dadosDoTitular: (clienteId: string) => Promise<DadosDoTitular>;
  descartar: (opcoes: { simular: boolean; anonimizarClientes?: boolean; anonimizarOperadores?: boolean }) => Promise<ResultadoDescarte>;
  politica: () => Promise<PoliticaPrivacidade>;
  salvarPolitica: (politica: NovaPoliticaPrivacidade) => Promise<PoliticaPrivacidade>;
  operadores: () => Promise<OperadorRevogado[]>;
  anonimizarOperador: (usuarioId: string, motivo: string) => Promise<void>;
  suporte: () => Promise<DiagnosticoSuporte>;
  buscarClientes: (q: string, opcoes?: { incluirInativos?: boolean; limite?: number; deslocamento?: number }) => Promise<Cliente[]>;
}

export interface PermissoesPrivacidade {
  /** CLIENTE_GERENCIAR ou PRIVACIDADE_GERENCIAR: registrar e listar solicitações. */
  atender: boolean;
  /** PRIVACIDADE_GERENCIAR: resolver, exportar os dados do titular e descartar. */
  gerenciar: boolean;
  /** PRIVACIDADE_GERENCIAR ou AUDITORIA_CONSULTAR: diagnóstico do suporte. */
  suporte: boolean;
}

const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';
const dia = (iso: string) => iso.slice(0, 10).split('-').reverse().join('/');
const dataHora = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });
const hoje = () => hojeNaLoja();

const TIPOS: Record<TipoSolicitacaoTitular, string> = {
  ACESSO: 'Acesso aos dados',
  CORRECAO: 'Correção de dados',
  ANONIMIZACAO: 'Anonimização',
};
const SITUACOES: Record<StatusSolicitacaoTitular, string> = { ABERTA: 'Aberta', ATENDIDA: 'Atendida', NEGADA: 'Negada' };
const MAX_TEXTO = 300;

type Bloco = 'solicitacoes' | 'descarte' | 'politica' | 'operadores' | 'suporte';

/**
 * Privacidade (SEC-01): atendimento das solicitações do titular (acesso, correção e anonimização), exportação dos
 * dados do cliente, descarte por retenção e diagnóstico do suporte. A API decide permissão, prazo e regras (por
 * exemplo, recusa anonimizar cliente com fiado em aberto); a tela orienta e esconde o que o perfil não pode fazer.
 * Os dados exportados ficam só na memória da tela.
 */
export function Privacidade({ servico, permissoes }: { servico: ServicoPrivacidade; permissoes: PermissoesPrivacidade }) {
  const blocos: { id: Bloco; rotulo: string }[] = [
    ...(permissoes.atender ? [{ id: 'solicitacoes' as const, rotulo: 'Solicitações do titular' }] : []),
    ...(permissoes.gerenciar ? [{ id: 'descarte' as const, rotulo: 'Descarte por retenção' }] : []),
    ...(permissoes.gerenciar ? [{ id: 'politica' as const, rotulo: 'Prazos e aviso' }] : []),
    ...(permissoes.gerenciar ? [{ id: 'operadores' as const, rotulo: 'Operadores' }] : []),
    ...(permissoes.suporte ? [{ id: 'suporte' as const, rotulo: 'Suporte' }] : []),
  ];
  const [bloco, setBloco] = useState<Bloco | undefined>(blocos[0]?.id);

  if (blocos.length === 0) return <section className="gestao"><p className="estado estado--alerta">Seu perfil não tem acesso à privacidade.</p></section>;
  return (
    <section className="gestao" aria-label="Privacidade">
      <h2>Privacidade</h2>
      <div className="gestao__barra" role="tablist" aria-label="Áreas da privacidade">
        {blocos.map((b) => (
          <button key={b.id} type="button" role="tab" aria-selected={bloco === b.id} onClick={() => setBloco(b.id)}>
            {b.rotulo}
          </button>
        ))}
      </div>
      {bloco === 'solicitacoes' && <Solicitacoes servico={servico} gerenciar={permissoes.gerenciar} />}
      {bloco === 'descarte' && <Descarte servico={servico} />}
      {bloco === 'politica' && <PoliticaDaLoja servico={servico} />}
      {bloco === 'operadores' && <Operadores servico={servico} />}
      {bloco === 'suporte' && <Suporte servico={servico} />}
    </section>
  );
}

function Solicitacoes({ servico, gerenciar }: { servico: ServicoPrivacidade; gerenciar: boolean }) {
  const [filtro, setFiltro] = useState<'' | StatusSolicitacaoTitular>('ABERTA');
  const [lista, setLista] = useState<SolicitacaoTitular[] | null>(null);
  const [nomes, setNomes] = useState<Map<string, string>>(new Map());
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [registrando, setRegistrando] = useState(false);
  const [resolvendo, setResolvendo] = useState<SolicitacaoTitular | null>(null);
  const [exportando, setExportando] = useState<SolicitacaoTitular | null>(null);

  const carregar = useCallback(() => {
    servico.solicitacoes(filtro || undefined).then(
      (l) => {
        setLista(l);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico, filtro]);
  useEffect(() => {
    carregar();
  }, [carregar]);
  useEffect(() => {
    buscarTodas((limite, deslocamento) => servico.buscarClientes('', { incluirInativos: true, limite, deslocamento })).then(
      (cs) => setNomes(new Map(cs.map((c) => [c.id, c.nome]))),
      () => undefined,
    );
  }, [servico]);

  const nomeDe = (id: string) => nomes.get(id) ?? 'Cliente';

  return (
    <>
      <div className="gestao__barra">
        <label>
          Situação
          <select value={filtro} onChange={(e) => setFiltro(e.target.value as '' | StatusSolicitacaoTitular)}>
            <option value="ABERTA">Abertas</option>
            <option value="ATENDIDA">Atendidas</option>
            <option value="NEGADA">Negadas</option>
            <option value="">Todas</option>
          </select>
        </label>
        <button type="button" className="botao-primario" onClick={() => { setOk(null); setRegistrando(true); }}>
          Registrar solicitação
        </button>
      </div>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {ok && <p className="estado estado--ok" role="status">{ok}</p>}
      {lista === null && !erro && <p className="gestao__dica">Carregando…</p>}
      {lista?.length === 0 && <p className="gestao__dica">Nenhuma solicitação nesta situação.</p>}
      <ul className="gestao__lista">
        {lista?.map((s) => {
          const vencida = s.status === 'ABERTA' && s.prazoAte < hoje();
          return (
            <li key={s.id} className="gestao__cartao">
              <p>
                <strong>{TIPOS[s.tipo]}</strong> · {nomeDe(s.clienteId)} · {SITUACOES[s.status]}
              </p>
              <p className="gestao__dica">
                Aberta em {dataHora(s.abertaEm)} · prazo até {dia(s.prazoAte)}
                {vencida && <strong className="estado estado--alerta"> · Prazo vencido</strong>}
              </p>
              {s.descricao && <p>{s.descricao}</p>}
              {s.resolucao && (
                <p className="gestao__dica">
                  Resolvida{s.resolvidaEm ? ` em ${dataHora(s.resolvidaEm)}` : ''}: {s.resolucao}
                </p>
              )}
              {gerenciar && (
                <div className="gestao__acoes">
                  {s.tipo === 'ACESSO' && (
                    <button type="button" onClick={() => setExportando(s)}>
                      Ver dados do titular
                    </button>
                  )}
                  {s.status === 'ABERTA' && (
                    <button type="button" onClick={() => { setOk(null); setResolvendo(s); }}>
                      Resolver
                    </button>
                  )}
                </div>
              )}
            </li>
          );
        })}
      </ul>
      {registrando && (
        <Janela titulo="Registrar solicitação" aoFechar={() => setRegistrando(false)}>
          <FormSolicitacao
            servico={servico}
            aoConcluir={() => {
              setRegistrando(false);
              setOk('Solicitação registrada.');
              carregar();
            }}
          />
        </Janela>
      )}
      {resolvendo && (
        <Janela titulo="Resolver solicitação" aoFechar={() => setResolvendo(null)}>
          <FormResolver
            servico={servico}
            solicitacao={resolvendo}
            cliente={nomeDe(resolvendo.clienteId)}
            aoConcluir={(msg) => {
              setResolvendo(null);
              setOk(msg);
              carregar();
            }}
          />
        </Janela>
      )}
      {exportando && (
        <Janela titulo="Dados do titular" aoFechar={() => setExportando(null)}>
          <DadosTitular servico={servico} clienteId={exportando.clienteId} />
        </Janela>
      )}
    </>
  );
}

function FormSolicitacao({ servico, aoConcluir }: { servico: ServicoPrivacidade; aoConcluir: () => void }) {
  const [busca, setBusca] = useState('');
  const [achados, setAchados] = useState<Cliente[] | null>(null);
  const [cliente, setCliente] = useState<Cliente | null>(null);
  const [tipo, setTipo] = useState<TipoSolicitacaoTitular>('ACESSO');
  const [descricao, setDescricao] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const trava = useRef(false);

  const procurar = () => {
    if (!busca.trim()) return;
    servico.buscarClientes(busca.trim(), { incluirInativos: true, limite: 20 }).then(
      (cs) => {
        setAchados(cs);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  };

  const enviar = async (e: FormEvent) => {
    e.preventDefault();
    if (trava.current) return;
    if (!cliente) return setErro('Escolha o cliente da solicitação.');
    if (descricao.length > MAX_TEXTO) return setErro(`A descrição aceita até ${MAX_TEXTO} caracteres.`);
    trava.current = true;
    setEnviando(true);
    try {
      await servico.abrirSolicitacao({ clienteId: cliente.id, tipo, ...(descricao.trim() ? { descricao: descricao.trim() } : {}) });
      aoConcluir();
    } catch (er) {
      setErro(mensagem(er));
    } finally {
      trava.current = false;
      setEnviando(false);
    }
  };

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Registrar solicitação">
      {cliente ? (
        <p>
          Cliente: <strong>{cliente.nome}</strong>{' '}
          <button type="button" onClick={() => setCliente(null)}>Trocar</button>
        </p>
      ) : (
        <>
          <label>
            Buscar cliente
            <input
              value={busca}
              onChange={(e) => setBusca(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter') {
                  e.preventDefault();
                  procurar();
                }
              }}
              placeholder="Nome, documento ou telefone"
            />
          </label>
          <button type="button" onClick={procurar}>Buscar</button>
          {achados?.length === 0 && <p className="gestao__dica">Nenhum cliente encontrado.</p>}
          <ul className="gestao__lista" aria-label="Clientes encontrados">
            {achados?.map((c) => (
              <li key={c.id}>
                <button type="button" onClick={() => setCliente(c)}>
                  {c.nome}{c.ativo ? '' : ' (inativo)'}
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
      <label>
        Tipo
        <select value={tipo} onChange={(e) => setTipo(e.target.value as TipoSolicitacaoTitular)}>
          {(Object.keys(TIPOS) as TipoSolicitacaoTitular[]).map((t) => (
            <option key={t} value={t}>{TIPOS[t]}</option>
          ))}
        </select>
      </label>
      <label>
        Descrição (opcional)
        <textarea value={descricao} maxLength={MAX_TEXTO} onChange={(e) => setDescricao(e.target.value)} rows={3} />
      </label>
      <p className="gestao__dica">Não repita documento nem contato do cliente na descrição: ela fica registrada.</p>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      <div className="gestao__acoes">
        <button type="submit" className="botao-primario" disabled={enviando}>
          {enviando ? 'Registrando…' : 'Registrar'}
        </button>
      </div>
    </form>
  );
}

function FormResolver({
  servico,
  solicitacao,
  cliente,
  aoConcluir,
}: {
  servico: ServicoPrivacidade;
  solicitacao: SolicitacaoTitular;
  cliente: string;
  aoConcluir: (mensagem: string) => void;
}) {
  const [decisao, setDecisao] = useState<'ATENDIDA' | 'NEGADA'>('ATENDIDA');
  const [resolucao, setResolucao] = useState('');
  const [ciente, setCiente] = useState(false);
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const trava = useRef(false);
  const anonimiza = decisao === 'ATENDIDA' && solicitacao.tipo === 'ANONIMIZACAO';

  const enviar = async (e: FormEvent) => {
    e.preventDefault();
    if (trava.current) return;
    const texto = resolucao.trim();
    if (texto.length < 3) return setErro('Informe a justificativa (pelo menos 3 caracteres).');
    if (texto.length > MAX_TEXTO) return setErro(`A justificativa aceita até ${MAX_TEXTO} caracteres.`);
    if (anonimiza && !ciente) return setErro('Confirme que a anonimização não pode ser desfeita.');
    trava.current = true;
    setEnviando(true);
    try {
      await servico.resolverSolicitacao(solicitacao.id, decisao, texto);
      aoConcluir(anonimiza ? 'Solicitação atendida e cadastro anonimizado.' : `Solicitação ${decisao === 'ATENDIDA' ? 'atendida' : 'negada'}.`);
    } catch (er) {
      setErro(mensagem(er));
    } finally {
      trava.current = false;
      setEnviando(false);
    }
  };

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Resolver solicitação">
      <p>
        {TIPOS[solicitacao.tipo]} · <strong>{cliente}</strong> · prazo até {dia(solicitacao.prazoAte)}
      </p>
      <label>
        Decisão
        <select value={decisao} onChange={(e) => { setDecisao(e.target.value as 'ATENDIDA' | 'NEGADA'); setCiente(false); }}>
          <option value="ATENDIDA">Atender</option>
          <option value="NEGADA">Negar</option>
        </select>
      </label>
      <label>
        Justificativa
        <textarea value={resolucao} maxLength={MAX_TEXTO} onChange={(e) => setResolucao(e.target.value)} rows={3} />
      </label>
      {anonimiza && (
        <label>
          <input type="checkbox" checked={ciente} onChange={(e) => setCiente(e.target.checked)} /> Entendo que a anonimização
          remove nome, documento e contato do cliente e não pode ser desfeita.
        </label>
      )}
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      <div className="gestao__acoes">
        <button type="submit" className="botao-primario" disabled={enviando}>
          {enviando ? 'Salvando…' : 'Confirmar'}
        </button>
      </div>
    </form>
  );
}

function DadosTitular({ servico, clienteId }: { servico: ServicoPrivacidade; clienteId: string }) {
  const [dados, setDados] = useState<DadosDoTitular | null>(null);
  const [erro, setErro] = useState<string | null>(null);

  useEffect(() => {
    let vivo = true;
    servico.dadosDoTitular(clienteId).then(
      (d) => vivo && setDados(d),
      (e) => vivo && setErro(mensagem(e)),
    );
    return () => {
      vivo = false;
      setDados(null);
    };
  }, [servico, clienteId]);

  const baixar = () => {
    if (!dados) return;
    const url = URL.createObjectURL(new Blob([JSON.stringify(dados, null, 2)], { type: 'application/json' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = `dados-titular-${dados.clienteId.slice(0, 8)}.json`;
    a.click();
    URL.revokeObjectURL(url);
  };

  if (erro) return <p className="estado estado--erro" role="alert">{erro}</p>;
  if (!dados) return <p className="gestao__dica">Carregando…</p>;
  return (
    <div className="gestao__form">
      <dl>
        <dt>Nome</dt><dd>{dados.nome ?? '—'}</dd>
        <dt>Documento</dt><dd>{dados.documento ?? '—'}</dd>
        <dt>Telefone</dt><dd>{dados.telefone ?? '—'}</dd>
        <dt>E-mail</dt><dd>{dados.email ?? '—'}</dd>
        <dt>Cadastro</dt>
        <dd>{dados.anonimizado ? 'Anonimizado' : dados.ativo ? 'Ativo' : 'Inativo'} · criado em {dataHora(dados.criadoEm)}</dd>
        <dt>Histórico</dt>
        <dd>{dados.historico.vendas.length} venda(s) · {dados.historico.titulos.length} título(s) de fiado</dd>
      </dl>
      <p className="gestao__dica">
        Gerado em {dataHora(dados.geradoEm)} e registrado na auditoria. Os dados ficam só nesta janela; entregue o arquivo
        ao titular por um meio seguro e apague a cópia depois.
      </p>
      <div className="gestao__acoes">
        <button type="button" className="botao-primario" onClick={baixar}>Baixar arquivo (JSON)</button>
      </div>
    </div>
  );
}

function Descarte({ servico }: { servico: ServicoPrivacidade }) {
  const [anonimizar, setAnonimizar] = useState(false);
  const [anonimizarOperadores, setAnonimizarOperadores] = useState(false);
  const [resultado, setResultado] = useState<ResultadoDescarte | null>(null);
  const [confirmando, setConfirmando] = useState(false);
  const [erro, setErro] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const trava = useRef(false);

  const rodar = async (simular: boolean) => {
    if (trava.current) return;
    trava.current = true;
    setOcupado(true);
    try {
      setResultado(await servico.descartar({ simular, anonimizarClientes: anonimizar, anonimizarOperadores }));
      setErro(null);
      setConfirmando(false);
    } catch (e) {
      setErro(mensagem(e));
    } finally {
      trava.current = false;
      setOcupado(false);
    }
  };

  return (
    <div className="gestao__form">
      <p className="gestao__dica">
        Simule antes: a simulação não apaga nada e mostra o que seria descartado pela retenção vigente.
      </p>
      <label>
        <input type="checkbox" checked={anonimizar} onChange={(e) => { setAnonimizar(e.target.checked); setConfirmando(false); }} />{' '}
        Incluir a anonimização de clientes sem movimento além do prazo
      </label>
      <label>
        <input type="checkbox" checked={anonimizarOperadores} onChange={(e) => { setAnonimizarOperadores(e.target.checked); setConfirmando(false); }} />{' '}
        Incluir a anonimização de operadores com acesso revogado além do prazo
      </label>
      <div className="gestao__acoes">
        <button type="button" disabled={ocupado} onClick={() => void rodar(true)}>Simular descarte</button>
        <button type="button" disabled={ocupado} onClick={() => setConfirmando(true)}>Executar descarte</button>
      </div>
      {confirmando && (
        <div role="alertdialog" aria-label="Confirmar descarte" className="estado estado--alerta">
          <p>
            Isto apaga as sessões vencidas
            {anonimizar || anonimizarOperadores
              ? ` e anonimiza ${[anonimizar && 'os clientes', anonimizarOperadores && 'os operadores'].filter(Boolean).join(' e ')} elegíveis, o que não pode ser desfeito`
              : ''}.
            A ação fica registrada na auditoria.
          </p>
          <div className="gestao__acoes">
            <button type="button" className="botao-primario botao-perigo" disabled={ocupado} onClick={() => void rodar(false)}>
              Confirmar execução
            </button>
            <button type="button" onClick={() => setConfirmando(false)}>Cancelar</button>
          </div>
        </div>
      )}
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {resultado && (
        <div className="estado estado--ok" role="status">
          <strong>{resultado.simulado ? 'Simulação (nada foi apagado)' : 'Descarte executado'}</strong>
          <ul>
            <li>Sessões vencidas (retenção de {resultado.retencaoSessaoDias} dias): {resultado.sessoesVencidas}</li>
            <li>
              Clientes sem movimento há mais de {resultado.clienteSemMovimentoMeses} meses: {resultado.clientesElegiveis}
            </li>
            {resultado.anonimizouClientes && <li>Clientes anonimizados: {resultado.clientesAnonimizados}</li>}
            <li>
              Operadores com acesso revogado há mais de {resultado.operadorRevogadoMeses} meses: {resultado.operadoresElegiveis}
            </li>
            {resultado.anonimizouOperadores && <li>Operadores anonimizados: {resultado.operadoresAnonimizados}</li>}
          </ul>
        </div>
      )}
    </div>
  );
}

function Suporte({ servico }: { servico: ServicoPrivacidade }) {
  const [d, setD] = useState<DiagnosticoSuporte | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const carregar = useCallback(() => {
    servico.suporte().then(
      (x) => {
        setD(x);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(() => {
    carregar();
  }, [carregar]);

  return (
    <div className="gestao__form">
      <p className="gestao__dica">Diagnóstico sem nome, documento, contato, e-mail, token nem identificador de pessoa.</p>
      <div className="gestao__acoes">
        <button type="button" onClick={carregar}>Atualizar</button>
      </div>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {d && (
        <dl aria-label="Diagnóstico">
          <dt>Gerado em</dt><dd>{dataHora(d.geradoEm)}</dd>
          <dt>Versão do esquema</dt><dd>{d.versaoEsquema}</dd>
          <dt>Usuários ativos</dt><dd>{d.usuariosAtivos}</dd>
          <dt>Sessões ativas</dt><dd>{d.sessoesAtivas}</dd>
          <dt>Clientes</dt><dd>{d.clientes} ({d.clientesAnonimizados} anonimizado(s))</dd>
          <dt>Solicitações</dt><dd>{d.solicitacoesAbertas} aberta(s) · {d.solicitacoesVencidas} vencida(s)</dd>
          <dt>Retenção</dt>
          <dd>
            sessão {d.retencaoSessaoDias} dias · cliente sem movimento {d.clienteSemMovimentoMeses} meses · resposta ao
            titular {d.prazoSolicitacaoDias} dias
          </dd>
          <dt>Auditoria nas últimas 24 h</dt>
          <dd>
            {Object.keys(d.auditoriaUltimas24h).length === 0
              ? 'sem registros'
              : Object.entries(d.auditoriaUltimas24h).map(([acao, n]) => `${acao}: ${n}`).join(' · ')}
          </dd>
        </dl>
      )}
    </div>
  );
}

const VAZIA: NovaPoliticaPrivacidade = {
  versao: 0,
  prazoSolicitacaoDias: 15,
  sessaoRetencaoDias: 30,
  clienteSemMovimentoMeses: 60,
  operadorRevogadoMeses: 12,
  encarregadoNome: null,
  encarregadoContato: null,
  avisoPrivacidade: null,
};

/** Prazos de retenção e resposta, encarregado e aviso de privacidade da loja (parametrizados, com versão). */
function PoliticaDaLoja({ servico }: { servico: ServicoPrivacidade }) {
  const [atual, setAtual] = useState<PoliticaPrivacidade | null>(null);
  const [f, setF] = useState<NovaPoliticaPrivacidade>(VAZIA);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const trava = useRef(false);

  const carregar = useCallback(() => {
    servico.politica().then(
      (p) => {
        setAtual(p);
        setF({ ...p });
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(() => {
    carregar();
  }, [carregar]);

  const numero = (campo: 'prazoSolicitacaoDias' | 'sessaoRetencaoDias' | 'clienteSemMovimentoMeses' | 'operadorRevogadoMeses') => (e: { target: { value: string } }) =>
    setF((x) => ({ ...x, [campo]: Number(e.target.value) }));
  const texto = (campo: 'encarregadoNome' | 'encarregadoContato' | 'avisoPrivacidade') => (e: { target: { value: string } }) =>
    setF((x) => ({ ...x, [campo]: e.target.value === '' ? null : e.target.value }));

  async function salvar(e: FormEvent) {
    e.preventDefault();
    if (trava.current) return;
    trava.current = true;
    setOcupado(true);
    setOk(null);
    try {
      const p = await servico.salvarPolitica(f);
      setAtual(p);
      setF({ ...p });
      setErro(null);
      setOk(`Política salva (versão ${p.versao}).`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      trava.current = false;
      setOcupado(false);
    }
  }

  if (!atual && !erro) return <p className="gestao__dica">Carregando…</p>;
  return (
    <form className="gestao__form" onSubmit={(e) => void salvar(e)} aria-label="Prazos e aviso de privacidade">
      {atual?.versao === 0 && (
        <p className="estado estado--alerta" role="status">
          Ainda não configurada: valem os padrões provisórios. Valide os prazos com o contador e o jurídico da loja e salve.
        </p>
      )}
      <label>
        Prazo para responder ao titular (dias)
        <input type="number" min={1} max={60} value={f.prazoSolicitacaoDias} onChange={numero('prazoSolicitacaoDias')} />
      </label>
      <label>
        Guardar sessões vencidas ou revogadas por (dias)
        <input type="number" min={1} max={365} value={f.sessaoRetencaoDias} onChange={numero('sessaoRetencaoDias')} />
      </label>
      <label>
        Cliente sem movimento elegível à anonimização após (meses)
        <input type="number" min={12} max={240} value={f.clienteSemMovimentoMeses} onChange={numero('clienteSemMovimentoMeses')} />
      </label>
      <label>
        Operador com acesso revogado elegível à anonimização após (meses)
        <input type="number" min={1} max={120} value={f.operadorRevogadoMeses} onChange={numero('operadorRevogadoMeses')} />
      </label>
      <label>
        Encarregado de dados (nome)
        <input value={f.encarregadoNome ?? ''} maxLength={120} onChange={texto('encarregadoNome')} autoComplete="off" />
      </label>
      <label>
        Contato do encarregado
        <input value={f.encarregadoContato ?? ''} maxLength={200} onChange={texto('encarregadoContato')} autoComplete="off" />
      </label>
      <label>
        Aviso de privacidade (mostrado no cadastro do cliente)
        <textarea rows={6} maxLength={4000} value={f.avisoPrivacidade ?? ''} onChange={texto('avisoPrivacidade')} />
      </label>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {ok && <p className="estado estado--ok" role="status">{ok}</p>}
      <div className="gestao__acoes">
        <button type="submit" className="botao-primario" disabled={ocupado}>Salvar política</button>
        <button type="button" onClick={carregar}>Descartar alterações</button>
      </div>
    </form>
  );
}

/** Operadores com acesso revogado: anonimização do cadastro (nome, e-mail e senha) com o motivo registrado. */
function Operadores({ servico }: { servico: ServicoPrivacidade }) {
  const [lista, setLista] = useState<OperadorRevogado[] | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [alvo, setAlvo] = useState<OperadorRevogado | null>(null);
  const [motivo, setMotivo] = useState('');
  const [ocupado, setOcupado] = useState(false);
  const trava = useRef(false);

  const carregar = useCallback(() => {
    servico.operadores().then(
      (l) => {
        setLista(l);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(() => {
    carregar();
  }, [carregar]);

  async function anonimizar(e: FormEvent) {
    e.preventDefault();
    if (!alvo || trava.current) return;
    if (motivo.trim().length < 5) return setErro('Registre o motivo (ao menos 5 caracteres), sem repetir nome ou e-mail.');
    trava.current = true;
    setOcupado(true);
    try {
      await servico.anonimizarOperador(alvo.id, motivo.trim());
      setOk('Cadastro do operador anonimizado.');
      setAlvo(null);
      setMotivo('');
      setErro(null);
      carregar();
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      trava.current = false;
      setOcupado(false);
    }
  }

  const situacao = (o: OperadorRevogado) =>
    o.anonimizado ? 'Anonimizado' : !o.elegivel ? 'Ainda tem acesso em outra loja' : o.alemDoPrazo ? 'Elegível (além do prazo)' : 'Elegível (dentro do prazo)';

  return (
    <>
      <p className="gestao__dica">
        Operadores com acesso revogado nesta loja. Só é possível anonimizar quem não tem acesso ativo em nenhuma loja; vendas,
        caixa e auditoria guardam apenas o identificador.
      </p>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {ok && <p className="estado estado--ok" role="status">{ok}</p>}
      {lista === null && !erro && <p className="gestao__dica">Carregando…</p>}
      {lista?.length === 0 && <p className="gestao__dica">Nenhum operador com acesso revogado.</p>}
      <ul className="gestao__lista">
        {lista?.map((o) => (
          <li key={o.id} className="gestao__cartao">
            <strong>{o.nome}</strong> · {o.anonimizado ? '—' : o.email}
            <div className="gestao__dica">Acesso revogado em {dia(o.revogadoEm)} · {situacao(o)}</div>
            {o.elegivel && (
              <button type="button" onClick={() => { setOk(null); setAlvo(o); setMotivo(''); }}>
                Anonimizar cadastro
              </button>
            )}
          </li>
        ))}
      </ul>
      {alvo && (
        <Janela titulo={`Anonimizar ${alvo.nome}`} aoFechar={() => setAlvo(null)}>
          <form className="gestao__form" onSubmit={(e) => void anonimizar(e)} aria-label="Anonimizar operador">
            <p className="estado estado--alerta">O nome, o e-mail e a senha deste operador serão removidos. Não há volta.</p>
            <label>
              Motivo
              <input value={motivo} maxLength={MAX_TEXTO} onChange={(e) => setMotivo(e.target.value)} autoComplete="off" />
            </label>
            <div className="gestao__acoes">
              <button type="submit" className="botao-primario botao-perigo" disabled={ocupado}>Anonimizar</button>
              <button type="button" onClick={() => setAlvo(null)}>Cancelar</button>
            </div>
          </form>
        </Janela>
      )}
    </>
  );
}
