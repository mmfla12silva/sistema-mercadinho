import {
  ErroApi,
  type AlteracaoCliente,
  type AvisoPrivacidade,
  type Cliente,
  type HistoricoCliente,
  type NovoCliente,
  type SituacaoFiadoCliente,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { coresDoTexto } from '../layout/cores';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';
import { formatarMoeda, paraCentavos } from '../pdv/dinheiro';

export interface ServicoClientes {
  buscar: (q: string, opcoes?: { incluirInativos?: boolean; limite?: number; deslocamento?: number }) => Promise<Cliente[]>;
  cadastrar: (cliente: NovoCliente) => Promise<Cliente>;
  alterar: (id: string, alteracao: AlteracaoCliente) => Promise<Cliente>;
  fiado: (id: string) => Promise<SituacaoFiadoCliente>;
  historico: (id: string) => Promise<HistoricoCliente>;
  /** Aviso de privacidade e encarregado da loja, mostrados no cadastro para informar o titular. */
  aviso?: () => Promise<AvisoPrivacidade>;
}

export interface PermissoesClientes {
  /** CLIENTE_GERENCIAR: trocar documento, inativar e reativar. */
  gerenciar: boolean;
  /** CLIENTE_GERENCIAR ou FINANCEIRO_CONSULTAR: ver vendas e títulos do cliente. */
  historico: boolean;
}

const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
/** Data de calendário (AAAA-MM-DD) sem passar pelo fuso: o vencimento não muda de dia na tela. */
const dia = (iso: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '—');
const dataHora = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });

/**
 * Cadastro de clientes (CLI-01) para quem tem CLIENTE_CADASTRAR ou CLIENTE_GERENCIAR. A API é a autoridade: documento
 * inválido, cliente duplicado e contato inválido voltam como erro e nada é gravado. Mostra a situação do fiado
 * (saldo, vencido, bloqueio) para a loja saber por que a cliente não pode comprar a prazo. Exige conexão.
 */
export function Clientes({ servico, permissoes }: { servico: ServicoClientes; permissoes: PermissoesClientes }) {
  const [busca, setBusca] = useState('');
  const [inativos, setInativos] = useState(false);
  const [ok, setOk] = useState<string | null>(null);
  const [selecionado, setSelecionado] = useState<Cliente | null>(null);
  const [novo, setNovo] = useState(false);

  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) => servico.buscar(busca.trim(), { incluirInativos: inativos, limite, deslocamento }),
    [servico, busca, inativos],
  );
  const pagina = useListaPaginada(buscarPagina);
  const { lista } = pagina;
  const erro = pagina.falha ? mensagem(pagina.falha) : null;

  const aoSalvar = (c: Cliente, texto: string) => {
    setOk(texto);
    setSelecionado(c);
    setNovo(false);
    pagina.recarregar();
  };

  return (
    <section className="gestao" aria-label="Clientes">
      <h2>Clientes</h2>
      {ok && !novo && !selecionado && (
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
        <label>
          Buscar (nome, CPF/CNPJ ou telefone)
          <input value={busca} onChange={(e) => setBusca(e.target.value)} autoComplete="off" />
        </label>
        {permissoes.gerenciar && (
          <label className="gestao__marca">
            <input type="checkbox" checked={inativos} onChange={(e) => setInativos(e.target.checked)} /> Mostrar inativos
          </label>
        )}
        <button
          type="button"
          onClick={() => {
            setNovo(true);
            setSelecionado(null);
            setOk(null);
          }}
        >
          Novo cliente
        </button>
      </div>

      {lista === null ? (
        <p>Carregando clientes…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum cliente encontrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de clientes">
          {lista.map((c) => (
            <li key={c.id}>
              <button
                type="button"
                className="gestao__cartao"
                onClick={() => {
                  setSelecionado(c);
                  setNovo(false);
                  setOk(null);
                }}
              >
                <span className="gestao__foto" aria-hidden="true" style={coresDoTexto(c.nome)}>
                  {c.nome.trim().charAt(0).toUpperCase()}
                </span>
                <strong>{c.nome}</strong>
                <span className="gestao__sku">{c.documento}</span>
                {c.telefone && <span className="gestao__sku">{c.telefone}</span>}
                <span className={c.ativo ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{c.ativo ? '✔ Ativo' : '⏸ Inativo'}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="clientes" />

      {(novo || selecionado) && (
        <Janela
          titulo={novo ? 'Novo cliente' : `Cliente ${selecionado!.nome}`}
          aoFechar={() => {
            setNovo(false);
            setSelecionado(null);
          }}
        >
          {ok && (
            <p role="status" aria-live="polite" className="estado estado--ok">
              ✔ {ok}
            </p>
          )}
          {novo && <NovoClienteForm servico={servico} aoCriar={(c) => aoSalvar(c, `Cliente ${c.nome} cadastrado.`)} aoCancelar={() => setNovo(false)} />}
          {selecionado && !novo && (
            <DetalheCliente key={selecionado.id} servico={servico} cliente={selecionado} permissoes={permissoes} aoMudar={(c, t) => aoSalvar(c, t)} />
          )}
        </Janela>
      )}
    </section>
  );
}

function NovoClienteForm({ servico, aoCriar, aoCancelar }: { servico: ServicoClientes; aoCriar: (c: Cliente) => void; aoCancelar: () => void }) {
  const [nome, setNome] = useState('');
  const [documento, setDocumento] = useState('');
  const [telefone, setTelefone] = useState('');
  const [email, setEmail] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const [aviso, setAviso] = useState<AvisoPrivacidade | null>(null);
  useEffect(() => {
    servico.aviso?.().then(setAviso, () => undefined);
  }, [servico]);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!nome.trim()) return setErro('Informe o nome.');
    if (!documento.trim()) return setErro('Informe o CPF ou CNPJ.');
    setErro(null);
    setEnviando(true);
    try {
      aoCriar(
        await servico.cadastrar({
          nome: nome.trim(),
          documento: documento.trim(),
          ...(telefone.trim() ? { telefone: telefone.trim() } : {}),
          ...(email.trim() ? { email: email.trim() } : {}),
        }),
      );
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Novo cliente">
      <label>
        Nome
        <input value={nome} onChange={(e) => setNome(e.target.value)} maxLength={160} autoComplete="off" />
      </label>
      <label>
        CPF ou CNPJ
        <input value={documento} onChange={(e) => setDocumento(e.target.value)} inputMode="numeric" autoComplete="off" />
      </label>
      <label>
        Telefone (opcional)
        <input value={telefone} onChange={(e) => setTelefone(e.target.value)} inputMode="tel" autoComplete="off" />
      </label>
      <label>
        E-mail (opcional)
        <input value={email} onChange={(e) => setEmail(e.target.value)} inputMode="email" autoComplete="off" />
      </label>
      {aviso && (aviso.avisoPrivacidade || aviso.encarregadoContato) && (
        <aside role="note" aria-label="Aviso de privacidade" className="gestao__dica">
          <strong>Aviso de privacidade</strong>
          {aviso.avisoPrivacidade && <p>{aviso.avisoPrivacidade}</p>}
          {(aviso.encarregadoNome || aviso.encarregadoContato) && (
            <p>
              Dúvidas e pedidos sobre seus dados: {[aviso.encarregadoNome, aviso.encarregadoContato].filter(Boolean).join(' · ')}
            </p>
          )}
        </aside>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Cadastrando…' : 'Cadastrar cliente'}
        </button>
        <button type="button" onClick={aoCancelar}>
          Cancelar
        </button>
      </div>
    </form>
  );
}

function DetalheCliente({
  servico,
  cliente,
  permissoes,
  aoMudar,
}: {
  servico: ServicoClientes;
  cliente: Cliente;
  permissoes: PermissoesClientes;
  aoMudar: (c: Cliente, texto: string) => void;
}) {
  const [nome, setNome] = useState(cliente.nome);
  const [documento, setDocumento] = useState(cliente.documentoMascarado ? '' : cliente.documento);
  const [telefone, setTelefone] = useState(cliente.telefone ?? '');
  const [email, setEmail] = useState(cliente.email ?? '');
  const [situacao, setSituacao] = useState<SituacaoFiadoCliente | null>(null);
  const [historico, setHistorico] = useState<HistoricoCliente | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);

  useEffect(() => {
    let vivo = true;
    servico.fiado(cliente.id).then((s) => vivo && setSituacao(s), () => undefined);
    if (permissoes.historico) servico.historico(cliente.id).then((h) => vivo && setHistorico(h), () => undefined);
    return () => {
      vivo = false;
    };
  }, [servico, cliente.id, cliente.atualizadoEm, permissoes.historico]);

  async function executar(acao: () => Promise<Cliente>, texto: string) {
    setErro(null);
    setOcupado(true);
    try {
      aoMudar(await acao(), texto);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setOcupado(false);
    }
  }

  function salvar(e: FormEvent) {
    e.preventDefault();
    if (!nome.trim()) return setErro('Informe o nome.');
    // Campos ausentes ficam como estão na API: só envia o contato que mudou e não está vazio.
    const alteracao: AlteracaoCliente = { nome: nome.trim() };
    if (telefone.trim() && telefone.trim() !== (cliente.telefone ?? '')) alteracao.telefone = telefone.trim();
    if (email.trim() && email.trim() !== (cliente.email ?? '')) alteracao.email = email.trim();
    if (permissoes.gerenciar && documento.trim() && documento.trim() !== cliente.documento) alteracao.documento = documento.trim();
    void executar(() => servico.alterar(cliente.id, alteracao), 'Dados do cliente salvos.');
  }

  return (
    <div className="gestao__detalhe">
      <p>
        <strong>{cliente.documento}</strong> · {cliente.ativo ? 'Ativo' : 'Inativo'} · cadastrado em {dataHora(cliente.criadoEm)}
      </p>

      <section aria-label="Situação do fiado">
        <h3>Fiado</h3>
        {situacao === null ? (
          <p>Consultando saldo…</p>
        ) : (
          <>
            <p data-testid="situacao-fiado" className={situacao.bloqueado ? 'estado estado--erro' : 'estado estado--ok'}>
              {situacao.bloqueado ? '⛔ Bloqueado para novas vendas: ' : '✔ Liberado para vender a prazo: '}
              {situacao.saldoEmAberto > 0 ? `saldo em aberto ${reais(situacao.saldoEmAberto)}` : 'sem fiado em aberto'}
            </p>
            {situacao.saldoEmAberto > 0 && (
              <ul>
                <li>
                  {situacao.titulosEmAberto} título(s) em aberto · próximo vencimento {dia(situacao.proximoVencimento)}
                </li>
                <li>Vencido: {reais(situacao.saldoVencido)}</li>
                <li>O bloqueio sai só com a quitação integral.</li>
              </ul>
            )}
          </>
        )}
      </section>

      <form className="gestao__form" onSubmit={salvar} aria-label="Dados do cliente">
        <h3>Dados</h3>
        <label>
          Nome
          <input value={nome} onChange={(e) => setNome(e.target.value)} maxLength={160} autoComplete="off" />
        </label>
        {permissoes.gerenciar && (
          <label>
            CPF ou CNPJ {cliente.documentoMascarado ? '(deixe em branco para manter)' : ''}
            <input value={documento} onChange={(e) => setDocumento(e.target.value)} inputMode="numeric" autoComplete="off" />
          </label>
        )}
        <label>
          Telefone
          <input value={telefone} onChange={(e) => setTelefone(e.target.value)} inputMode="tel" autoComplete="off" />
        </label>
        <label>
          E-mail
          <input value={email} onChange={(e) => setEmail(e.target.value)} inputMode="email" autoComplete="off" />
        </label>
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={ocupado}>
            Salvar dados
          </button>
          {permissoes.gerenciar && (
            <button
              type="button"
              disabled={ocupado}
              onClick={() =>
                void executar(
                  () => servico.alterar(cliente.id, { ativo: !cliente.ativo }),
                  cliente.ativo ? 'Cliente inativado.' : 'Cliente reativado.',
                )
              }
            >
              {cliente.ativo ? 'Inativar cliente' : 'Reativar cliente'}
            </button>
          )}
        </div>
        {permissoes.gerenciar && cliente.ativo && <p className="gestao__dica">Cliente com fiado em aberto não pode ser inativado.</p>}
      </form>

      {permissoes.historico && (
        <section aria-label="Histórico do cliente">
          <h3>Histórico</h3>
          {historico === null ? (
            <p>Carregando histórico…</p>
          ) : (
            <>
              <h4>Vendas</h4>
              {historico.vendas.length === 0 ? (
                <p>Nenhuma venda para este cliente.</p>
              ) : (
                <ul aria-label="Vendas do cliente">
                  {historico.vendas.map((v) => (
                    <li key={v.id}>
                      Venda {v.numero} · {dataHora(v.criadoEm)} · {reais(v.total)}
                      {v.fiado > 0 ? ` (a prazo ${reais(v.fiado)})` : ''}
                    </li>
                  ))}
                </ul>
              )}
              <h4>Títulos de fiado</h4>
              {historico.titulos.length === 0 ? (
                <p>Nenhum título de fiado.</p>
              ) : (
                <ul aria-label="Títulos do cliente">
                  {historico.titulos.map((t) => (
                    <li key={t.id}>
                      Título {t.numero} · vence em {dia(t.vencimento)}
                      {t.prazoDias ? ` (prazo de ${t.prazoDias} dias)` : ''} · valor {reais(t.valor)} · saldo {reais(t.saldo)}
                    </li>
                  ))}
                </ul>
              )}
            </>
          )}
        </section>
      )}
    </div>
  );
}
