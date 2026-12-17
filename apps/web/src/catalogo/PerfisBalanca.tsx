import { ErroApi, type LeituraEtiqueta, type NovoPerfilBalanca, type PerfilBalanca } from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';

export interface ServicoBalanca {
  perfis: () => Promise<PerfilBalanca[]>;
  criarPerfil: (perfil: NovoPerfilBalanca) => Promise<PerfilBalanca>;
  alterarPerfil: (perfilId: string, perfil: NovoPerfilBalanca) => Promise<PerfilBalanca>;
  interpretarEtiqueta: (codigo: string) => Promise<LeituraEtiqueta>;
}

const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';
const moeda = (n: number) => n.toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });
const numero = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
const TAMANHO_EAN13 = 13;

interface Campos {
  nome: string;
  equipamento: string;
  prefixo: string;
  tamanhoCodigo: string;
  tamanhoValor: string;
  tipoValor: 'PESO' | 'TOTAL';
  unidadePeso: 'KG' | 'G';
  casasValor: string;
  digitoEan: boolean;
  ativo: boolean;
}
const VAZIO: Campos = {
  nome: '',
  equipamento: '',
  prefixo: '2',
  tamanhoCodigo: '5',
  tamanhoValor: '6',
  tipoValor: 'PESO',
  unidadePeso: 'G',
  casasValor: '0',
  digitoEan: true,
  ativo: true,
};
const doPerfil = (p: PerfilBalanca): Campos => ({
  nome: p.nome,
  equipamento: p.equipamento,
  prefixo: p.prefixo,
  tamanhoCodigo: String(p.tamanhoCodigo),
  tamanhoValor: String(p.tamanhoValor),
  tipoValor: p.tipoValor,
  unidadePeso: p.unidadePeso ?? 'G',
  casasValor: String(p.casasValor),
  digitoEan: p.digitoEan,
  ativo: p.ativo,
});
const inteiro = (t: string): number | null => (/^\d+$/.test(t.trim()) ? Number(t.trim()) : null);

/**
 * Perfis de etiqueta de balança (CAT-02): layout de cada equipamento homologado (prefixo, tamanhos, casas e unidade).
 * A API valida o layout (13 posições, unidade do peso) e a tela só reflete o erro. "Testar etiqueta" lê um código
 * pela mesma rota do PDV, para conferir produto, quantidade e total com uma etiqueta impressa pelo equipamento.
 * Exige CATALOGO_GERENCIAR para alterar e conexão.
 */
export function PerfisBalanca({ servico, podeEditar }: { servico: ServicoBalanca; podeEditar: boolean }) {
  const [perfis, setPerfis] = useState<PerfilBalanca[] | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [editando, setEditando] = useState<PerfilBalanca | null>(null);
  const [campos, setCampos] = useState<Campos>(VAZIO);
  const [salvando, setSalvando] = useState(false);
  const [codigoTeste, setCodigoTeste] = useState('');
  const [leitura, setLeitura] = useState<LeituraEtiqueta | null>(null);
  const [erroTeste, setErroTeste] = useState<string | null>(null);

  const carregar = useCallback(() => {
    servico.perfis().then(
      (p) => {
        setPerfis(p);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(() => carregar(), [carregar]);

  const mudar = <K extends keyof Campos>(k: K, v: Campos[K]) => {
    setCampos((c) => ({ ...c, [k]: v }));
    setOk(null);
  };
  const soma = campos.prefixo.length + (inteiro(campos.tamanhoCodigo) ?? 0) + (inteiro(campos.tamanhoValor) ?? 0) + (campos.digitoEan ? 1 : 0);

  function iniciar(p: PerfilBalanca | null) {
    setErro(null);
    setOk(null);
    setEditando(p);
    setCampos(p ? doPerfil(p) : VAZIO);
  }

  async function salvar(e: FormEvent) {
    e.preventDefault();
    setErro(null);
    setOk(null);
    const tc = inteiro(campos.tamanhoCodigo);
    const tv = inteiro(campos.tamanhoValor);
    const casas = inteiro(campos.casasValor);
    if (!campos.nome.trim() || !campos.equipamento.trim()) return setErro('Informe o nome do perfil e o equipamento homologado.');
    if (!/^\d{1,4}$/.test(campos.prefixo)) return setErro('O prefixo tem de 1 a 4 dígitos.');
    if (tc === null || tv === null || casas === null) return setErro('Tamanhos e casas decimais devem ser números inteiros.');
    if (soma !== TAMANHO_EAN13) return setErro(`Prefixo, código, valor e dígito verificador somam ${soma}; devem somar ${TAMANHO_EAN13} posições.`);
    const perfil: NovoPerfilBalanca = {
      nome: campos.nome.trim(),
      equipamento: campos.equipamento.trim(),
      prefixo: campos.prefixo,
      tamanhoCodigo: tc,
      tamanhoValor: tv,
      tipoValor: campos.tipoValor,
      unidadePeso: campos.tipoValor === 'PESO' ? campos.unidadePeso : null,
      casasValor: casas,
      digitoEan: campos.digitoEan,
      ativo: campos.ativo,
    };
    setSalvando(true);
    try {
      if (editando) await servico.alterarPerfil(editando.id, perfil);
      else await servico.criarPerfil(perfil);
      iniciar(null);
      setOk(editando ? `Perfil ${perfil.nome} atualizado.` : `Perfil ${perfil.nome} cadastrado.`);
      carregar();
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setSalvando(false);
    }
  }

  async function testar(e: FormEvent) {
    e.preventDefault();
    setLeitura(null);
    setErroTeste(null);
    if (!/^\d{13}$/.test(codigoTeste.trim())) return setErroTeste('Informe os 13 dígitos da etiqueta.');
    try {
      setLeitura(await servico.interpretarEtiqueta(codigoTeste.trim()));
    } catch (falha) {
      setErroTeste(mensagem(falha));
    }
  }

  return (
    <section className="gestao" aria-label="Perfis de balança">
      <h2>Balança</h2>
      <p className="gestao__dica">
        Cada equipamento homologado imprime a etiqueta num layout de 13 posições. Cadastre o layout lido na etiqueta real da loja e teste abaixo antes de
        vender.
      </p>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      {ok && (
        <p role="status" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}

      {perfis === null ? (
        <p>Carregando perfis…</p>
      ) : perfis.length === 0 ? (
        <p>Nenhum perfil cadastrado. Sem perfil, a etiqueta da balança não é reconhecida no PDV.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Perfis cadastrados">
          {perfis.map((p) => (
            <li key={p.id}>
              <strong>{p.nome}</strong>
              <span>{p.equipamento}</span>
              <span className="gestao__sku">
                Prefixo {p.prefixo} · código {p.tamanhoCodigo} · valor {p.tamanhoValor} ({p.tipoValor === 'PESO' ? `peso em ${p.unidadePeso}` : 'total'},{' '}
                {p.casasValor} casas){p.digitoEan ? ' · com dígito' : ''}
              </span>
              <span className={p.ativo ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{p.ativo ? 'Ativo' : 'Inativo'}</span>
              {podeEditar && (
                <div className="gestao__acoes">
                  <button type="button" onClick={() => iniciar(p)}>
                    Editar {p.nome}
                  </button>
                </div>
              )}
            </li>
          ))}
        </ul>
      )}

      {podeEditar ? (
        <form className="gestao__form" onSubmit={(e) => void salvar(e)} aria-label={editando ? 'Editar perfil' : 'Novo perfil'}>
          <h3>{editando ? `Editar ${editando.nome}` : 'Novo perfil'}</h3>
          <label>
            Nome do perfil
            <input value={campos.nome} onChange={(e) => mudar('nome', e.target.value)} maxLength={60} autoComplete="off" />
          </label>
          <label>
            Equipamento homologado
            <input value={campos.equipamento} onChange={(e) => mudar('equipamento', e.target.value)} maxLength={80} autoComplete="off" />
          </label>
          <label>
            Prefixo (1 a 4 dígitos)
            <input value={campos.prefixo} onChange={(e) => mudar('prefixo', e.target.value)} maxLength={4} inputMode="numeric" autoComplete="off" />
          </label>
          <label>
            Dígitos do código do produto
            <input value={campos.tamanhoCodigo} onChange={(e) => mudar('tamanhoCodigo', e.target.value)} inputMode="numeric" autoComplete="off" />
          </label>
          <label>
            Dígitos do valor
            <input value={campos.tamanhoValor} onChange={(e) => mudar('tamanhoValor', e.target.value)} inputMode="numeric" autoComplete="off" />
          </label>
          <label>
            O valor da etiqueta é
            <select value={campos.tipoValor} onChange={(e) => mudar('tipoValor', e.target.value as 'PESO' | 'TOTAL')}>
              <option value="PESO">Peso</option>
              <option value="TOTAL">Total a pagar</option>
            </select>
          </label>
          {campos.tipoValor === 'PESO' && (
            <label>
              Unidade do peso
              <select value={campos.unidadePeso} onChange={(e) => mudar('unidadePeso', e.target.value as 'KG' | 'G')}>
                <option value="G">Gramas (G)</option>
                <option value="KG">Quilos (KG)</option>
              </select>
            </label>
          )}
          <label>
            Casas decimais do valor (0 a 4)
            <input value={campos.casasValor} onChange={(e) => mudar('casasValor', e.target.value)} inputMode="numeric" autoComplete="off" />
          </label>
          <label className="gestao__marca">
            <input type="checkbox" checked={campos.digitoEan} onChange={(e) => mudar('digitoEan', e.target.checked)} /> A etiqueta termina com dígito verificador EAN-13
          </label>
          {editando && (
            <label className="gestao__marca">
              <input type="checkbox" checked={campos.ativo} onChange={(e) => mudar('ativo', e.target.checked)} /> Perfil ativo
            </label>
          )}
          <p className="gestao__dica" role="note">
            Posições: {soma} de {TAMANHO_EAN13}.
          </p>
          <div className="gestao__acoes">
            <button type="submit" disabled={salvando}>
              {salvando ? 'Salvando…' : editando ? 'Salvar perfil' : 'Cadastrar perfil'}
            </button>
            {editando && (
              <button type="button" onClick={() => iniciar(null)}>
                Cancelar edição
              </button>
            )}
          </div>
        </form>
      ) : (
        <p className="gestao__dica">Você pode consultar, mas só quem gerencia o catálogo altera os perfis.</p>
      )}

      <form className="gestao__form" onSubmit={(e) => void testar(e)} aria-label="Testar etiqueta">
        <h3>Testar etiqueta</h3>
        <label>
          Código da etiqueta (13 dígitos)
          <input value={codigoTeste} onChange={(e) => setCodigoTeste(e.target.value)} maxLength={13} inputMode="numeric" autoComplete="off" />
        </label>
        <div className="gestao__acoes">
          <button type="submit">Interpretar etiqueta</button>
        </div>
        {erroTeste && (
          <p role="alert" className="estado estado--erro">
            ✖ {erroTeste}
          </p>
        )}
        {leitura && (
          <div role="status" className="estado estado--ok" aria-label="Resultado da leitura">
            <strong>{leitura.produto.descricao}</strong> ({leitura.produto.sku})
            <br />
            Quantidade {numero(leitura.quantidade)} {leitura.produto.unidade} × {moeda(leitura.precoUnitario)} = {moeda(leitura.total)}
            {leitura.totalEtiqueta != null && (
              <>
                <br />
                Total impresso na etiqueta {moeda(leitura.totalEtiqueta)}
                {leitura.diferencaCentavos ? ` · diferença de ${leitura.diferencaCentavos} centavo(s)` : ' · confere com o calculado'}
              </>
            )}
            <br />
            Saldo {numero(leitura.saldo)} {leitura.saldoSuficiente ? '' : '· saldo insuficiente'} · perfil {leitura.equipamento}
          </div>
        )}
      </form>
    </section>
  );
}
