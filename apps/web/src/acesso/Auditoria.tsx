import { ErroApi, type FiltroAuditoria, type RegistroAuditoria, type UsuarioDaLoja } from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';

export interface ServicoAuditoria {
  auditoria: (filtro?: FiltroAuditoria) => Promise<RegistroAuditoria[]>;
  /** Só para quem também gerencia usuários: alimenta o filtro por operador. */
  usuarios?: () => Promise<UsuarioDaLoja[]>;
}

/** Módulos auditáveis = tipo do alvo gravado pela API. */
export const MODULOS_AUDITORIA: Array<[string, string]> = [
  ['USUARIO', 'Usuários'],
  ['PERFIL', 'Perfis e permissões'],
  ['SESSAO', 'Sessões'],
  ['LOJA', 'Loja e configurações'],
  ['PRODUTO', 'Produtos'],
  ['AJUSTE_ESTOQUE', 'Ajustes de estoque'],
  ['VENDA', 'Vendas'],
  ['TURNO_CAIXA', 'Turnos de caixa'],
  ['CAIXA_MOVIMENTO', 'Movimentos de caixa'],
  ['CLIENTE', 'Clientes'],
  ['CONTA_RECEBER', 'Contas a receber'],
  ['CONTA_PAGAR', 'Contas a pagar'],
  ['FECHAMENTO', 'Fechamento financeiro'],
  ['PEDIDO_COMPRA', 'Compras'],
  ['SOLICITACAO_TITULAR', 'Privacidade'],
];

const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível consultar a auditoria. Confira a conexão e tente de novo.');
const rotuloModulo = (tipo: string | null): string => (tipo ? (MODULOS_AUDITORIA.find(([c]) => c === tipo)?.[1] ?? tipo) : '—');
const quando = (iso: string): string => new Date(iso).toLocaleString('pt-BR');

/** Início do dia local em ISO; `somarDias` serve para o limite superior (exclusivo) do período. */
function limiteDoDia(dia: string, somarDias = 0): string {
  const [a, m, d] = dia.split('-').map(Number);
  return new Date(a!, m! - 1, d! + somarDias).toISOString();
}

/**
 * Consulta da trilha de auditoria da loja (AUDITORIA_CONSULTAR): filtros por período, operador, módulo e ação e
 * detalhe do registro (data/hora, loja, operador e referência). A API só devolve a loja da sessão e nunca grava
 * segredos; a tela apenas apresenta o que ela devolve. Exige conexão.
 */
export function Auditoria({ servico }: { servico: ServicoAuditoria }) {
  const [de, setDe] = useState('');
  const [ate, setAte] = useState('');
  const [operadorId, setOperadorId] = useState('');
  const [modulo, setModulo] = useState('');
  const [acao, setAcao] = useState('');
  const [operadores, setOperadores] = useState<UsuarioDaLoja[]>([]);
  const [filtro, setFiltro] = useState<FiltroAuditoria>({});
  const [erroFiltro, setErro] = useState<string | null>(null);
  const [aberto, setAberto] = useState<string | null>(null);

  const buscarPagina = useCallback((limite: number, deslocamento: number) => servico.auditoria({ ...filtro, limite, deslocamento }), [servico, filtro]);
  const pagina = useListaPaginada(buscarPagina);
  const { lista: registros, carregando } = pagina;
  const erro = erroFiltro ?? (pagina.falha ? mensagem(pagina.falha) : null);
  /** Filtro novo (mesmo igual ao anterior) consulta de novo desde o início. */
  const consultar = (novo: FiltroAuditoria) => {
    setErro(null);
    setAberto(null);
    setFiltro({ ...novo });
  };
  useEffect(() => {
    servico.usuarios?.().then(setOperadores, () => undefined);
  }, [servico]);

  function aplicar(e: FormEvent) {
    e.preventDefault();
    if (de && ate && ate < de) return setErro('A data final não pode ser anterior à inicial.');
    consultar({
      ...(de ? { de: limiteDoDia(de) } : {}),
      ...(ate ? { ate: limiteDoDia(ate, 1) } : {}),
      ...(operadorId ? { operadorId } : {}),
      ...(modulo ? { modulo } : {}),
      ...(acao.trim() ? { acao: acao.trim().toUpperCase() } : {}),
    });
  }
  function limpar() {
    setDe('');
    setAte('');
    setOperadorId('');
    setModulo('');
    setAcao('');
    consultar({});
  }

  return (
    <div className="gestao__auditoria">
      <form className="gestao__form gestao__filtros" onSubmit={aplicar} aria-label="Filtros da auditoria">
        <label>
          De
          <input type="date" value={de} onChange={(e) => setDe(e.target.value)} />
        </label>
        <label>
          Até
          <input type="date" value={ate} onChange={(e) => setAte(e.target.value)} />
        </label>
        {servico.usuarios && (
          <label>
            Operador
            <select value={operadorId} onChange={(e) => setOperadorId(e.target.value)}>
              <option value="">Todos</option>
              {operadores.map((u) => (
                <option key={u.id} value={u.id}>
                  {u.nome ?? u.email}
                </option>
              ))}
            </select>
          </label>
        )}
        <label>
          Módulo
          <select value={modulo} onChange={(e) => setModulo(e.target.value)}>
            <option value="">Todos</option>
            {MODULOS_AUDITORIA.map(([codigo, rotulo]) => (
              <option key={codigo} value={codigo}>
                {rotulo}
              </option>
            ))}
          </select>
        </label>
        <label>
          Ação (código exato)
          <input value={acao} onChange={(e) => setAcao(e.target.value)} maxLength={60} placeholder="PERFIL_ALTERADO" autoComplete="off" />
        </label>
        <button type="submit" disabled={carregando}>
          Filtrar
        </button>
        <button type="button" onClick={limpar} disabled={carregando}>
          Limpar filtros
        </button>
      </form>

      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}{' '}
          <button type="button" onClick={() => consultar({})}>
            Tentar de novo
          </button>
        </p>
      )}
      {carregando && <p role="status">Consultando a auditoria…</p>}
      {registros !== null && !carregando && !erro && (
        <p role="status" aria-live="polite">
          {registros.length === 0 ? 'Nenhum registro para os filtros informados.' : `${registros.length} registro(s).`}
        </p>
      )}
      {registros !== null && registros.length > 0 && (
        <div className="gestao__rolagem">
        <table className="gestao__tabela" aria-label="Registros de auditoria, do mais recente ao mais antigo">
          <thead>
            <tr>
              <th scope="col">Data e hora</th>
              <th scope="col">Operador</th>
              <th scope="col">Módulo</th>
              <th scope="col">Ação</th>
              <th scope="col">Detalhe</th>
            </tr>
          </thead>
          <tbody>
            {registros.map((r) => (
              <RegistroLinha key={r.id} r={r} aberto={aberto === r.id} alternar={() => setAberto(aberto === r.id ? null : r.id)} />
            ))}
          </tbody>
        </table>
        </div>
      )}
      <AvisoListaParcial pagina={pagina} nome="registros" />
    </div>
  );
}

function RegistroLinha({ r, aberto, alternar }: { r: RegistroAuditoria; aberto: boolean; alternar: () => void }) {
  const operador = r.operadorNome ?? r.operadorEmail ?? 'Sistema';
  return (
    <>
      <tr>
        <td>{quando(r.criadaEm)}</td>
        <td>{operador}</td>
        <td>{rotuloModulo(r.alvoTipo)}</td>
        <td>{r.acao}</td>
        <td>
          <button type="button" aria-expanded={aberto} aria-label={`${aberto ? 'Ocultar' : 'Ver'} detalhe de ${r.acao} em ${quando(r.criadaEm)}`} onClick={alternar}>
            {aberto ? 'Ocultar' : 'Ver'}
          </button>
        </td>
      </tr>
      {aberto && (
        <tr>
          <td colSpan={5}>
            <dl className="gestao__detalhe" aria-label="Detalhe do registro">
              <dt>Data e hora</dt>
              <dd>{quando(r.criadaEm)}</dd>
              <dt>Loja</dt>
              <dd>{r.lojaId ?? '—'}</dd>
              <dt>Operador</dt>
              <dd>{r.operadorEmail ? `${operador} (${r.operadorEmail})` : operador}</dd>
              <dt>Referência</dt>
              <dd>{r.alvoTipo ? `${r.alvoTipo} ${r.alvoId ?? ''}`.trim() : '—'}</dd>
              <dt>Requisição</dt>
              <dd>{r.requisicaoId ?? '—'}</dd>
              <dt>Detalhe</dt>
              <dd>{r.detalhe ?? '—'}</dd>
            </dl>
          </td>
        </tr>
      )}
    </>
  );
}
