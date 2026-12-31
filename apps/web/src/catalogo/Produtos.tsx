import { ErroApi, type DadosEmbalagem, type EmbalagemProduto, type NovoProduto, type PrecoHistorico, type Produto, type Unidade } from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { coresDoTexto } from '../layout/cores';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';
import { centavosParaCampo, formatarMoeda, lerValorEmCentavos, paraCentavos } from '../pdv/dinheiro';

export interface ServicoProdutos {
  buscar: (filtro: { q?: string; incluirInativos?: boolean; limite?: number; deslocamento?: number }) => Promise<Produto[]>;
  criar: (produto: NovoProduto) => Promise<Produto>;
  atualizar: (id: string, dados: { descricao: string; unidade: Unidade; ativo: boolean; pesavel?: boolean; codigoBalanca?: string }) => Promise<Produto>;
  alterarPreco: (id: string, preco: number, motivo?: string) => Promise<Produto>;
  historicoPrecos: (id: string) => Promise<PrecoHistorico[]>;
  adicionarCodigo: (id: string, codigo: string) => Promise<Produto>;
  removerCodigo: (id: string, codigoId: string) => Promise<Produto>;
  adicionarEmbalagem: (id: string, dados: DadosEmbalagem) => Promise<Produto>;
  alterarEmbalagem: (id: string, embalagemId: string, dados: DadosEmbalagem) => Promise<Produto>;
}

const UNIDADES: Unidade[] = ['UN', 'KG', 'G', 'L', 'ML', 'CX', 'PCT'];
const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
/** Fator da embalagem: aceita "12", "0,5" e "1.5"; maior que zero, até 3 casas. A API confere a compatibilidade com a unidade. */
export function lerFator(texto: string): number | null {
  const t = texto.trim().replace(',', '.');
  if (!/^\d+(\.\d{1,3})?$/.test(t)) return null;
  const n = Number(t);
  return n > 0 ? n : null;
}
const separarCodigos = (texto: string): string[] => [...new Set(texto.split(/[\s,;]+/).map((c) => c.trim()).filter(Boolean))];

/**
 * Cadastro de produtos (CAT-01) para quem tem CATALOGO_GERENCIAR. A API é a autoridade: SKU e códigos duplicados,
 * preço e pesável inválidos voltam como erro e nada é gravado. Preço antigo permanece no histórico. Exige conexão.
 */
export function Produtos({ servico }: { servico: ServicoProdutos }) {
  const [busca, setBusca] = useState('');
  const [inativos, setInativos] = useState(false);
  const [ok, setOk] = useState<string | null>(null);
  const [selecionado, setSelecionado] = useState<Produto | null>(null);
  const [novo, setNovo] = useState(false);

  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) => servico.buscar({ q: busca.trim() || undefined, incluirInativos: inativos, limite, deslocamento }),
    [servico, busca, inativos],
  );
  const pagina = useListaPaginada(buscarPagina);
  const { lista } = pagina;
  const erro = pagina.falha ? mensagem(pagina.falha) : null;

  const aoSalvar = (p: Produto, texto: string) => {
    setOk(texto);
    setSelecionado(p);
    setNovo(false);
    pagina.recarregar();
  };

  return (
    <section className="gestao" aria-label="Produtos">
      <h2>Produtos</h2>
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
          Buscar (descrição, SKU ou código)
          <input value={busca} onChange={(e) => setBusca(e.target.value)} autoComplete="off" />
        </label>
        <label className="gestao__marca">
          <input type="checkbox" checked={inativos} onChange={(e) => setInativos(e.target.checked)} /> Mostrar inativos
        </label>
        <button
          type="button"
          onClick={() => {
            setNovo(true);
            setSelecionado(null);
            setOk(null);
          }}
        >
          Novo produto
        </button>
      </div>

      {lista === null ? (
        <p>Carregando produtos…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum produto encontrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de produtos">
          {lista.map((p) => (
            <li key={p.id}>
              <button
                type="button"
                className="gestao__cartao"
                onClick={() => {
                  setSelecionado(p);
                  setNovo(false);
                  setOk(null);
                }}
              >
                <span className="gestao__foto" aria-hidden="true" style={coresDoTexto(p.descricao)}>
                  {p.descricao.trim().charAt(0).toUpperCase()}
                </span>
                <strong>{p.descricao}</strong>
                <span className="gestao__sku">{p.sku}</span>
                <span className="gestao__preco">
                  {reais(p.preco)} <small>/ {p.unidade}</small>
                </span>
                <span className={p.ativo ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{p.ativo ? '✔ Ativo' : '⏸ Inativo'}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="produtos" />

      {(novo || selecionado) && (
        <Janela titulo={novo ? 'Novo produto' : `Produto ${selecionado!.sku}`} aoFechar={() => { setNovo(false); setSelecionado(null); }}>
          {ok && (
            <p role="status" aria-live="polite" className="estado estado--ok">
              ✔ {ok}
            </p>
          )}
          {novo && <NovoProdutoForm servico={servico} aoCriar={(p) => aoSalvar(p, `Produto ${p.sku} cadastrado.`)} aoCancelar={() => setNovo(false)} />}
          {selecionado && !novo && <EditarProduto key={selecionado.id} servico={servico} produto={selecionado} aoMudar={(p, t) => aoSalvar(p, t)} />}
        </Janela>
      )}
    </section>
  );
}

function NovoProdutoForm({ servico, aoCriar, aoCancelar }: { servico: ServicoProdutos; aoCriar: (p: Produto) => void; aoCancelar: () => void }) {
  const [sku, setSku] = useState('');
  const [descricao, setDescricao] = useState('');
  const [unidade, setUnidade] = useState<Unidade>('UN');
  const [preco, setPreco] = useState('');
  const [codigos, setCodigos] = useState('');
  const [pesavel, setPesavel] = useState(false);
  const [codigoBalanca, setCodigoBalanca] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!sku.trim()) return setErro('Informe o SKU.');
    if (!descricao.trim()) return setErro('Informe a descrição.');
    const centavos = lerValorEmCentavos(preco);
    if (centavos === null) return setErro('Preço inválido (ex.: 12,90).');
    if (pesavel && !codigoBalanca.trim()) return setErro('Produto pesável precisa do código de balança.');
    setErro(null);
    setEnviando(true);
    try {
      const lista = separarCodigos(codigos);
      aoCriar(
        await servico.criar({
          sku: sku.trim(),
          descricao: descricao.trim(),
          unidade,
          preco: centavos / 100,
          ...(lista.length > 0 ? { codigos: lista } : {}),
          ...(pesavel ? { pesavel: true, codigoBalanca: codigoBalanca.trim() } : {}),
        }),
      );
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Novo produto">
      <label>
        SKU
        <input value={sku} onChange={(e) => setSku(e.target.value)} maxLength={40} autoComplete="off" />
      </label>
      <label>
        Descrição
        <input value={descricao} onChange={(e) => setDescricao(e.target.value)} maxLength={160} autoComplete="off" />
      </label>
      <label>
        Unidade
        <select value={unidade} onChange={(e) => setUnidade(e.target.value as Unidade)}>
          {UNIDADES.map((u) => (
            <option key={u}>{u}</option>
          ))}
        </select>
      </label>
      <label>
        Preço (R$)
        <input value={preco} onChange={(e) => setPreco(e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <label>
        Códigos de barras (separe por vírgula ou espaço)
        <input value={codigos} onChange={(e) => setCodigos(e.target.value)} autoComplete="off" />
      </label>
      <label className="gestao__marca">
        <input type="checkbox" checked={pesavel} onChange={(e) => setPesavel(e.target.checked)} /> Produto pesável (etiqueta da balança)
      </label>
      {pesavel && (
        <label>
          Código de balança (PLU)
          <input value={codigoBalanca} onChange={(e) => setCodigoBalanca(e.target.value)} maxLength={10} autoComplete="off" />
        </label>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Cadastrando…' : 'Cadastrar produto'}
        </button>
        <button type="button" onClick={aoCancelar}>
          Cancelar
        </button>
      </div>
    </form>
  );
}

function EditarProduto({ servico, produto, aoMudar }: { servico: ServicoProdutos; produto: Produto; aoMudar: (p: Produto, texto: string) => void }) {
  const [descricao, setDescricao] = useState(produto.descricao);
  const [unidade, setUnidade] = useState<Unidade>(produto.unidade);
  const [ativo, setAtivo] = useState(produto.ativo);
  const [pesavel, setPesavel] = useState(!!produto.pesavel);
  const [codigoBalanca, setCodigoBalanca] = useState(produto.codigoBalanca ?? '');
  const [preco, setPreco] = useState(centavosParaCampo(paraCentavos(produto.preco)));
  const [motivo, setMotivo] = useState('');
  const [codigo, setCodigo] = useState('');
  const [historico, setHistorico] = useState<PrecoHistorico[] | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const [editandoEmb, setEditandoEmb] = useState<EmbalagemProduto | null>(null);
  const [nomeEmb, setNomeEmb] = useState('');
  const [tipoEmb, setTipoEmb] = useState<'CX' | 'PCT'>('CX');
  const [fatorEmb, setFatorEmb] = useState('');

  useEffect(() => {
    let vivo = true;
    servico.historicoPrecos(produto.id).then((h) => vivo && setHistorico(h), () => vivo && setHistorico([]));
    return () => {
      vivo = false;
    };
  }, [servico, produto.id, produto.preco]);

  /** Devolve se a API aceitou: quem chama só limpa o formulário no sucesso, para não perder o que foi digitado no erro. */
  async function executar(acao: () => Promise<Produto>, texto: string): Promise<boolean> {
    setErro(null);
    setOcupado(true);
    try {
      aoMudar(await acao(), texto);
      return true;
    } catch (falha) {
      setErro(mensagem(falha));
      return false;
    } finally {
      setOcupado(false);
    }
  }

  function salvarDados(e: FormEvent) {
    e.preventDefault();
    if (!descricao.trim()) return setErro('Informe a descrição.');
    if (pesavel && !codigoBalanca.trim()) return setErro('Produto pesável precisa do código de balança.');
    void executar(
      () => servico.atualizar(produto.id, { descricao: descricao.trim(), unidade, ativo, pesavel, ...(pesavel ? { codigoBalanca: codigoBalanca.trim() } : {}) }),
      `Produto ${produto.sku} atualizado.`,
    );
  }
  function salvarPreco(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorEmCentavos(preco);
    if (centavos === null) return setErro('Preço inválido (ex.: 12,90).');
    if (centavos === paraCentavos(produto.preco)) return setErro('O preço informado é o preço vigente.');
    void executar(() => servico.alterarPreco(produto.id, centavos / 100, motivo.trim() || undefined), `Preço de ${produto.sku} alterado; o anterior ficou no histórico.`);
  }
  function incluirCodigo(e: FormEvent) {
    e.preventDefault();
    if (!codigo.trim()) return setErro('Informe o código.');
    const digitado = codigo.trim();
    setCodigo('');
    void executar(() => servico.adicionarCodigo(produto.id, digitado), `Código ${digitado} adicionado.`);
  }

  function limparEmbalagem() {
    setEditandoEmb(null);
    setNomeEmb('');
    setTipoEmb('CX');
    setFatorEmb('');
  }
  function editarEmbalagem(e: EmbalagemProduto) {
    setErro(null);
    setEditandoEmb(e);
    setNomeEmb(e.nome);
    setTipoEmb(e.tipo);
    setFatorEmb(String(e.fator).replace('.', ','));
  }
  function salvarEmbalagem(ev: FormEvent) {
    ev.preventDefault();
    if (!nomeEmb.trim()) return setErro('Informe o nome da embalagem (ex.: Caixa com 12).');
    const fator = lerFator(fatorEmb);
    if (fator === null) return setErro('Fator inválido: informe quanto da unidade de venda cabe na embalagem (maior que zero, até 3 casas).');
    const dados: DadosEmbalagem = { nome: nomeEmb.trim(), tipo: tipoEmb, fator };
    const nome = nomeEmb.trim();
    if (editandoEmb) {
      const id = editandoEmb.id;
      void executar(() => servico.alterarEmbalagem(produto.id, id, { ...dados, ativo: editandoEmb.ativo }), `Embalagem ${nome} atualizada. O novo fator vale para recebimentos futuros.`).then((deu) => deu && limparEmbalagem());
    } else {
      void executar(() => servico.adicionarEmbalagem(produto.id, dados), `Embalagem ${nome} adicionada.`).then((deu) => deu && limparEmbalagem());
    }
  }
  function alternarEmbalagem(e: EmbalagemProduto) {
    void executar(
      () => servico.alterarEmbalagem(produto.id, e.id, { nome: e.nome, tipo: e.tipo, fator: e.fator, ativo: !e.ativo }),
      `Embalagem ${e.nome} ${e.ativo ? 'inativada' : 'reativada'}.`,
    );
  }

  return (
    <div className="gestao__form" aria-label={`Produto ${produto.sku}`}>
      <h3>
        {produto.sku} · {produto.descricao}
      </h3>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <form onSubmit={salvarDados} aria-label="Dados do produto" className="gestao__form">
        <label>
          Descrição
          <input value={descricao} onChange={(e) => setDescricao(e.target.value)} maxLength={160} autoComplete="off" />
        </label>
        <label>
          Unidade
          <select value={unidade} onChange={(e) => setUnidade(e.target.value as Unidade)}>
            {UNIDADES.map((u) => (
              <option key={u}>{u}</option>
            ))}
          </select>
        </label>
        <label className="gestao__marca">
          <input type="checkbox" checked={ativo} onChange={(e) => setAtivo(e.target.checked)} /> Ativo (inativar preserva o histórico)
        </label>
        <label className="gestao__marca">
          <input type="checkbox" checked={pesavel} onChange={(e) => setPesavel(e.target.checked)} /> Produto pesável
        </label>
        {pesavel && (
          <label>
            Código de balança (PLU)
            <input value={codigoBalanca} onChange={(e) => setCodigoBalanca(e.target.value)} maxLength={10} autoComplete="off" />
          </label>
        )}
        <button type="submit" disabled={ocupado}>
          Salvar dados
        </button>
      </form>

      <form onSubmit={salvarPreco} aria-label="Preço do produto" className="gestao__form">
        <h4>Preço</h4>
        <label>
          Novo preço (R$)
          <input value={preco} onChange={(e) => setPreco(e.target.value)} inputMode="decimal" autoComplete="off" />
        </label>
        <label>
          Motivo (opcional)
          <input value={motivo} onChange={(e) => setMotivo(e.target.value)} maxLength={200} autoComplete="off" />
        </label>
        <button type="submit" disabled={ocupado}>
          Alterar preço
        </button>
        {historico && historico.length > 0 && (
          <ul className="gestao__lista">
            {historico.map((h) => (
              <li key={h.id}>
                {reais(h.preco)} · desde {new Date(h.vigenteDe).toLocaleDateString('pt-BR')}
                {h.vigenteAte ? ` até ${new Date(h.vigenteAte).toLocaleDateString('pt-BR')}` : ' (vigente)'}
                {h.motivo ? ` · ${h.motivo}` : ''}
              </li>
            ))}
          </ul>
        )}
      </form>

      <div className="gestao__form">
        <h4>Códigos de barras</h4>
        {produto.codigos.length === 0 ? (
          <p>Nenhum código cadastrado. O produto só é achado por SKU ou descrição.</p>
        ) : (
          <ul className="gestao__lista">
            {produto.codigos.map((c) => (
              <li key={c.id}>
                {c.codigo}{' '}
                <button type="button" disabled={ocupado} onClick={() => void executar(() => servico.removerCodigo(produto.id, c.id), `Código ${c.codigo} removido.`)} aria-label={`Remover código ${c.codigo}`}>
                  Remover
                </button>
              </li>
            ))}
          </ul>
        )}
        <form onSubmit={incluirCodigo} aria-label="Novo código" className="gestao__form">
          <label>
            Adicionar código
            <input value={codigo} onChange={(e) => setCodigo(e.target.value)} maxLength={64} autoComplete="off" />
          </label>
          <button type="submit" disabled={ocupado}>
            Adicionar
          </button>
        </form>
      </div>

      <div className="gestao__form" aria-label="Embalagens do produto">
        <h4>Embalagens (caixa e pacote)</h4>
        <p className="gestao__dica">
          O fator é quanto de {produto.unidade} cabe na embalagem. Receber uma caixa converte para {produto.unidade} e guarda o fator da época; mudar o fator
          vale só para recebimentos futuros.
        </p>
        {(produto.embalagens ?? []).length === 0 ? (
          <p>Nenhuma embalagem cadastrada.</p>
        ) : (
          <ul className="gestao__lista" aria-label="Embalagens cadastradas">
            {(produto.embalagens ?? []).map((e) => (
              <li key={e.id}>
                {e.nome} ({e.tipo === 'CX' ? 'caixa' : 'pacote'}) · fator {String(e.fator).replace('.', ',')} {produto.unidade} · {e.ativo ? 'ativa' : 'inativa'}{' '}
                <button type="button" disabled={ocupado} onClick={() => editarEmbalagem(e)} aria-label={`Editar embalagem ${e.nome}`}>
                  Editar
                </button>{' '}
                <button type="button" disabled={ocupado} onClick={() => alternarEmbalagem(e)} aria-label={`${e.ativo ? 'Inativar' : 'Reativar'} embalagem ${e.nome}`}>
                  {e.ativo ? 'Inativar' : 'Reativar'}
                </button>
              </li>
            ))}
          </ul>
        )}
        <form onSubmit={salvarEmbalagem} aria-label={editandoEmb ? 'Editar embalagem' : 'Nova embalagem'} className="gestao__form">
          <label>
            Nome da embalagem
            <input value={nomeEmb} onChange={(e) => setNomeEmb(e.target.value)} maxLength={40} autoComplete="off" />
          </label>
          <label>
            Tipo
            <select value={tipoEmb} onChange={(e) => setTipoEmb(e.target.value as 'CX' | 'PCT')}>
              <option value="CX">Caixa</option>
              <option value="PCT">Pacote</option>
            </select>
          </label>
          <label>
            Fator (em {produto.unidade})
            <input value={fatorEmb} onChange={(e) => setFatorEmb(e.target.value)} inputMode="decimal" autoComplete="off" />
          </label>
          <button type="submit" disabled={ocupado}>
            {editandoEmb ? 'Salvar embalagem' : 'Adicionar embalagem'}
          </button>
          {editandoEmb && (
            <button type="button" onClick={limparEmbalagem}>
              Cancelar edição
            </button>
          )}
        </form>
      </div>
    </div>
  );
}
