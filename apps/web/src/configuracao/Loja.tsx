import {
  ErroApi,
  type ConfiguracaoLoja,
  type MeioPagamento,
  type MeioPagamentoConfigurado,
  type NovaPoliticaLoja,
  type PoliticaLoja,
  type TerminalLoja,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { lerValor } from './Expediente';

export interface ServicoLoja {
  obter: () => Promise<ConfiguracaoLoja>;
  renomearLoja: (nome: string) => Promise<ConfiguracaoLoja['loja']>;
  definirFuso: (fuso: string) => Promise<ConfiguracaoLoja['loja']>;
  gravarPolitica: (politica: NovaPoliticaLoja) => Promise<PoliticaLoja>;
  definirMeioPagamento: (meio: MeioPagamento, ativo: boolean) => Promise<MeioPagamentoConfigurado[]>;
  criarTerminal: (codigo: string, nome: string) => Promise<TerminalLoja>;
  atualizarTerminal: (terminalId: string, nome: string, ativo: boolean) => Promise<TerminalLoja>;
}

const MEIOS: Record<MeioPagamento, string> = {
  DINHEIRO: 'Dinheiro',
  CARTAO_DEBITO: 'Cartão de débito',
  CARTAO_CREDITO: 'Cartão de crédito',
  PIX: 'Pix',
};

/** Fusos do Brasil aceitos pela API, do mais adiantado ao mais atrasado. */
const FUSOS: [string, string][] = [
  ['America/Noronha', 'Fernando de Noronha (UTC−2)'],
  ['America/Sao_Paulo', 'Brasília, São Paulo e Sul (UTC−3)'],
  ['America/Belem', 'Belém (UTC−3)'],
  ['America/Fortaleza', 'Fortaleza (UTC−3)'],
  ['America/Recife', 'Recife (UTC−3)'],
  ['America/Bahia', 'Salvador (UTC−3)'],
  ['America/Maceio', 'Maceió e Aracaju (UTC−3)'],
  ['America/Araguaina', 'Palmas (UTC−3)'],
  ['America/Santarem', 'Santarém (UTC−3)'],
  ['America/Cuiaba', 'Cuiabá, Mato Grosso (UTC−4)'],
  ['America/Campo_Grande', 'Campo Grande (UTC−4)'],
  ['America/Manaus', 'Manaus (UTC−4)'],
  ['America/Porto_Velho', 'Porto Velho (UTC−4)'],
  ['America/Boa_Vista', 'Boa Vista (UTC−4)'],
  ['America/Rio_Branco', 'Rio Branco (UTC−5)'],
  ['America/Eirunepe', 'Eirunepé, oeste do Amazonas (UTC−5)'],
];

const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';
const texto = (n: number | null) => (n == null ? '' : n.toFixed(2).replace('.', ','));

interface CamposPolitica {
  desconto: string;
  sangria: string;
  estorno: string;
  ajuste: string;
  prazo: 15 | 30;
  exigirTerminal: boolean;
}

const campos = (p: PoliticaLoja): CamposPolitica => ({
  desconto: String(p.descontoLimitePercentual).replace('.', ','),
  sangria: texto(p.sangriaLimite),
  estorno: texto(p.estornoLimite),
  ajuste: texto(p.ajusteLimite),
  prazo: p.fiadoPrazoDias,
  exigirTerminal: p.exigirTerminalCadastrado,
});

/**
 * Configuração da loja (CFG-01): nome, alçadas e prazo do fiado, meios de pagamento e terminais. Alterar exige
 * LOJA_CONFIGURAR e conexão; a API valida, aplica e audita cada mudança, e a tela só a reflete.
 */
export function Loja({ servico, online = true, aoRenomear }: { servico: ServicoLoja; online?: boolean; aoRenomear?: () => void }) {
  const [config, setConfig] = useState<ConfiguracaoLoja | null>(null);
  const [nome, setNome] = useState('');
  const [fuso, setFuso] = useState('');
  const [politica, setPolitica] = useState<CamposPolitica | null>(null);
  const [codigo, setCodigo] = useState('');
  const [nomeTerminal, setNomeTerminal] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);

  const carregar = useCallback(
    () =>
      servico.obter().then(
        (c) => {
          setConfig(c);
          setNome(c.loja.nome);
          setFuso(c.loja.fuso);
          setPolitica(campos(c.politica));
        },
        (e) => setErro(mensagem(e)),
      ),
    [servico],
  );
  useEffect(() => {
    void carregar();
  }, [carregar]);

  async function executar(acao: () => Promise<unknown>, sucesso: string): Promise<boolean> {
    setErro(null);
    setOk(null);
    setOcupado(true);
    try {
      await acao();
      setOk(sucesso);
      return true;
    } catch (falha) {
      setErro(mensagem(falha));
      return false;
    } finally {
      setOcupado(false);
    }
  }

  async function salvarNome(e: FormEvent) {
    e.preventDefault();
    const novo = nome.trim();
    if (!novo) return setErro('Informe o nome da loja.');
    const feito = await executar(async () => {
      const loja = await servico.renomearLoja(novo);
      setConfig((c) => c && { ...c, loja });
    }, 'Nome da loja salvo.');
    if (feito) aoRenomear?.();
  }

  async function salvarFuso(e: FormEvent) {
    e.preventDefault();
    const feito = await executar(async () => {
      const loja = await servico.definirFuso(fuso);
      setConfig((c) => c && { ...c, loja });
    }, 'Fuso horário salvo.');
    if (feito) aoRenomear?.();
  }

  async function salvarPolitica(e: FormEvent) {
    e.preventDefault();
    if (!config || !politica) return;
    const desconto = lerValor(politica.desconto);
    const sangria = lerValor(politica.sangria);
    const estorno = politica.estorno.trim() ? lerValor(politica.estorno) : null;
    const ajuste = politica.ajuste.trim() ? lerValor(politica.ajuste) : null;
    if (desconto === null || desconto > 100) return setErro('O limite de desconto deve ser um percentual de 0 a 100.');
    if (sangria === null) return setErro('Informe o limite de sangria em reais.');
    if ((politica.estorno.trim() && estorno === null) || (politica.ajuste.trim() && ajuste === null))
      return setErro('Informe os limites em reais ou deixe em branco.');
    await executar(async () => {
      const gravada = await servico.gravarPolitica({
        versao: config.politica.versao,
        descontoLimitePercentual: desconto,
        sangriaLimite: sangria,
        estornoLimite: estorno,
        ajusteLimite: ajuste,
        fiadoPrazoDias: politica.prazo,
        exigirTerminalCadastrado: politica.exigirTerminal,
      });
      setConfig((c) => c && { ...c, politica: gravada });
      setPolitica(campos(gravada));
    }, 'Alçadas e fiado salvos.');
  }

  const alternarMeio = (meio: MeioPagamento, ativo: boolean) =>
    executar(async () => {
      const meios = await servico.definirMeioPagamento(meio, ativo);
      setConfig((c) => c && { ...c, meiosPagamento: meios });
    }, `${MEIOS[meio]} ${ativo ? 'habilitado' : 'desabilitado'}.`);

  async function adicionarTerminal(e: FormEvent) {
    e.preventDefault();
    if (!codigo.trim() || !nomeTerminal.trim()) return setErro('Informe o código e o nome do terminal.');
    await executar(async () => {
      const terminal = await servico.criarTerminal(codigo.trim(), nomeTerminal.trim());
      setConfig((c) => c && { ...c, terminais: [...c.terminais, terminal] });
      setCodigo('');
      setNomeTerminal('');
    }, 'Terminal cadastrado.');
  }

  const alternarTerminal = (t: TerminalLoja) =>
    executar(async () => {
      const atualizado = await servico.atualizarTerminal(t.id, t.nome, !t.ativo);
      setConfig((c) => c && { ...c, terminais: c.terminais.map((x) => (x.id === t.id ? atualizado : x)) });
    }, `Terminal ${t.codigo} ${t.ativo ? 'desativado' : 'ativado'}.`);

  const desabilitado = ocupado || !online;
  const mudar = (parte: Partial<CamposPolitica>) => setPolitica((p) => p && { ...p, ...parte });

  return (
    <section className="gestao" aria-label="Loja">
      <h2>Loja</h2>
      {!online && <p className="estado estado--alerta">⚠ A configuração da loja precisa de conexão.</p>}
      {/* preso abaixo do cabeçalho: o retorno das ações do fim da página continua à vista */}
      <div className="loja__aviso">
        {ok && (
          <p role="status" className="estado estado--ok">
            ✔ {ok}
          </p>
        )}
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
      </div>
      {!config || !politica ? (
        !erro && <p>Carregando configuração…</p>
      ) : (
        <>
          <form className="gestao__form" onSubmit={(e) => void salvarNome(e)} aria-label="Nome da loja">
            <label>
              Nome da loja
              <input value={nome} onChange={(e) => setNome(e.target.value)} maxLength={120} />
            </label>
            <button type="submit" disabled={desabilitado}>
              Salvar nome
            </button>
          </form>

          <form className="gestao__form" onSubmit={(e) => void salvarFuso(e)} aria-label="Fuso horário da loja">
            <label>
              Fuso horário da loja
              <select value={fuso} onChange={(e) => setFuso(e.target.value)}>
                {FUSOS.map(([id, rotulo]) => (
                  <option key={id} value={id}>
                    {rotulo}
                  </option>
                ))}
              </select>
            </label>
            <p className="gestao__dica">
              Define o dia de vendas, relatórios, vencimentos e validade, inclusive em datas passadas. Fechamentos já
              gravados não mudam.
            </p>
            <button type="submit" disabled={desabilitado}>
              Salvar fuso
            </button>
          </form>

          <h3>Alçadas e fiado</h3>
          <form className="gestao__form" onSubmit={(e) => void salvarPolitica(e)} aria-label="Alçadas e fiado">
            <label>
              Desconto sem aprovação (% do subtotal)
              <input inputMode="decimal" value={politica.desconto} onChange={(e) => mudar({ desconto: e.target.value })} />
            </label>
            <label>
              Sangria sem autorização (R$)
              <input inputMode="decimal" value={politica.sangria} onChange={(e) => mudar({ sangria: e.target.value })} />
            </label>
            <label>
              Estorno: alçada superior acima de (R$, em branco = sem limite)
              <input inputMode="decimal" value={politica.estorno} onChange={(e) => mudar({ estorno: e.target.value })} />
            </label>
            <label>
              Ajuste de estoque: alçada superior acima de (R$, em branco = sem limite)
              <input inputMode="decimal" value={politica.ajuste} onChange={(e) => mudar({ ajuste: e.target.value })} />
            </label>
            <label>
              Prazo do fiado
              <select value={politica.prazo} onChange={(e) => mudar({ prazo: e.target.value === '15' ? 15 : 30 })}>
                <option value={15}>15 dias</option>
                <option value={30}>30 dias</option>
              </select>
            </label>
            <label>
              <span>
                <input type="checkbox" checked={politica.exigirTerminal} onChange={(e) => mudar({ exigirTerminal: e.target.checked })} />{' '}
                Exigir terminal cadastrado para abrir o caixa
              </span>
            </label>
            <p className="gestao__dica">Vale para operações futuras; o que já foi registrado mantém a regra anterior.</p>
            <button type="submit" disabled={desabilitado}>
              Salvar alçadas
            </button>
          </form>

          <h3>Meios de pagamento</h3>
          <fieldset className="gestao__form" disabled={desabilitado}>
            <legend>Aceitos nas vendas</legend>
            {config.meiosPagamento.map((m) => (
              <label key={m.meio}>
                <span>
                  <input type="checkbox" checked={m.ativo} onChange={(e) => void alternarMeio(m.meio, e.target.checked)} />{' '}
                  {MEIOS[m.meio]}
                </span>
              </label>
            ))}
          </fieldset>

          <h3>Terminais</h3>
          {config.terminais.length === 0 ? (
            <p>Nenhum terminal cadastrado.</p>
          ) : (
            <ul aria-label="Terminais cadastrados">
              {config.terminais.map((t) => (
                <li key={t.id}>
                  <strong>{t.codigo}</strong> · {t.nome} · {t.ativo ? '✔ Ativo' : '⏸ Desativado'}{' '}
                  <button type="button" disabled={desabilitado} onClick={() => void alternarTerminal(t)} aria-label={`${t.ativo ? 'Desativar' : 'Ativar'} terminal ${t.codigo}`}>
                    {t.ativo ? 'Desativar' : 'Ativar'}
                  </button>
                </li>
              ))}
            </ul>
          )}
          <form className="gestao__form" onSubmit={(e) => void adicionarTerminal(e)} aria-label="Novo terminal">
            <label>
              Código (o mesmo usado ao abrir o caixa, ex.: CAIXA-01)
              <input value={codigo} onChange={(e) => setCodigo(e.target.value)} maxLength={40} />
            </label>
            <label>
              Nome do terminal
              <input value={nomeTerminal} onChange={(e) => setNomeTerminal(e.target.value)} maxLength={80} />
            </label>
            <button type="submit" disabled={desabilitado}>
              Cadastrar terminal
            </button>
          </form>
        </>
      )}
    </section>
  );
}
