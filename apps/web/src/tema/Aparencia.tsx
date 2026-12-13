import {
  avaliarCorPrimaria,
  COR_PRIMARIA_PADRAO,
  ErroApi,
  ESTADOS_SEMANTICOS,
  normalizarCor,
  type EstadoSemantico,
} from '@mercadinho/contracts';
import { useEffect, useId, useState } from 'react';
import { ehConflito, type TemaVigente } from './useTema';

const rotuloOrigem = { api: 'gravado na loja', local: 'cópia deste aparelho (sem confirmação da API)', padrao: 'padrão do sistema' } as const;

/**
 * Configurações → Aparência. Quem tem LOJA_CONFIGURAR escolhe a cor primária, vê a prévia na própria interface,
 * pode cancelar ou restaurar o padrão e só então confirma a gravação. A API valida de novo e decide.
 */
export function Aparencia({ vigente, previa, definirPrevia, salvar, recarregar, podeEditar, online }: {
  vigente: TemaVigente;
  previa: string | null;
  definirPrevia: (cor: string | null) => void;
  salvar: (cor: string) => Promise<TemaVigente>;
  recarregar: () => Promise<void>;
  podeEditar: boolean;
  online: boolean;
}) {
  const idCor = useId();
  const [texto, setTexto] = useState(vigente.corPrimaria);
  const [salvando, setSalvando] = useState(false);
  const [resultado, setResultado] = useState<{ tipo: EstadoSemantico; mensagem: string } | null>(null);
  const avaliacao = avaliarCorPrimaria(texto);
  const alterado = (normalizarCor(texto) ?? texto) !== vigente.corPrimaria;

  // sai da tela sem confirmar: a prévia é descartada e a interface volta ao tema salvo
  useEffect(() => () => definirPrevia(null), [definirPrevia]);
  // outra pessoa gravou (ou a API respondeu depois): acompanha o tema vigente enquanto não há edição em curso
  useEffect(() => {
    if (previa === null) setTexto(vigente.corPrimaria);
  }, [vigente.corPrimaria, previa]);

  function mudar(valor: string) {
    setTexto(valor);
    setResultado(null);
    const a = avaliarCorPrimaria(valor);
    // a prévia só aplica cor com contraste; cor inválida mantém a última prévia boa e mostra o motivo
    if (a.valida && a.cor) definirPrevia(a.cor);
  }

  function cancelar() {
    definirPrevia(null);
    setTexto(vigente.corPrimaria);
    setResultado({ tipo: 'alerta', mensagem: 'Alteração cancelada. A interface voltou ao tema salvo.' });
  }

  function restaurarPadrao() {
    setTexto(COR_PRIMARIA_PADRAO);
    definirPrevia(COR_PRIMARIA_PADRAO);
    setResultado({ tipo: 'alerta', mensagem: 'Cor padrão em prévia. Confirme para gravar na loja.' });
  }

  async function confirmar() {
    if (!avaliacao.valida || !avaliacao.cor) return;
    setSalvando(true);
    setResultado(null);
    try {
      const novo = await salvar(avaliacao.cor);
      setTexto(novo.corPrimaria);
      setResultado({ tipo: 'sucesso', mensagem: `Tema gravado (versão ${novo.versao}). Os quatro canais carregam esta cor.` });
    } catch (e) {
      if (ehConflito(e)) {
        await recarregar().catch(() => undefined);
        setResultado({ tipo: 'erro', mensagem: 'Outra pessoa alterou o tema. A versão atual foi carregada; confira a cor e confirme de novo.' });
      } else {
        setResultado({ tipo: 'erro', mensagem: e instanceof ErroApi ? e.message : e instanceof Error ? e.message : 'Não foi possível gravar o tema.' });
      }
    } finally {
      setSalvando(false);
    }
  }

  const bloqueioGravar = !podeEditar ? 'Seu perfil não pode alterar a aparência da loja.' : !online ? 'Gravar o tema exige conexão com a API.' : null;

  return (
    <section className="aparencia" aria-labelledby="titulo-aparencia">
      <h2 id="titulo-aparencia">Configurações · Aparência</h2>
      <p className="aparencia__origem" data-testid="origem-tema">
        Tema em uso: <strong>{vigente.corPrimaria}</strong> ({rotuloOrigem[vigente.origem]}, versão {vigente.versao})
      </p>

      <div className="aparencia__campos">
        <label htmlFor={idCor}>Cor primária (#RRGGBB)</label>
        <div className="aparencia__linha">
          <input
            type="color"
            aria-label="Seletor de cor primária"
            value={normalizarCor(texto)?.toLowerCase() ?? '#0f766e'}
            onChange={(e) => mudar(e.target.value)}
            disabled={!podeEditar}
          />
          <input
            id={idCor}
            value={texto}
            onChange={(e) => mudar(e.target.value)}
            disabled={!podeEditar}
            aria-invalid={!avaliacao.valida}
            aria-describedby={`${idCor}-ajuda`}
            spellCheck={false}
            maxLength={7}
          />
        </div>
        <p id={`${idCor}-ajuda`} className={avaliacao.valida ? 'aparencia__ajuda' : 'aparencia__ajuda aparencia__ajuda--erro'} role={avaliacao.valida ? undefined : 'alert'}>
          {avaliacao.valida
            ? `✔ Contraste ${avaliacao.razaoSobreBranco.toFixed(2).replace('.', ',')}:1 com branco e ${avaliacao.razaoSobreFundo.toFixed(2).replace('.', ',')}:1 com o fundo claro (mínimo 4,5:1).`
            : `✖ ${avaliacao.motivo}`}
        </p>
      </div>

      <div className="aparencia__previa" aria-label="Prévia do tema">
        <h3>Prévia</h3>
        <p>
          <button type="button" className="botao-primario">
            Botão principal
          </button>{' '}
          <a href="#previa" onClick={(e) => e.preventDefault()}>
            Link de exemplo
          </a>
        </p>
        <ul className="aparencia__amostra">
          <li>Item comum</li>
          <li aria-current="true" className="is-ativo">
            Item selecionado
          </li>
        </ul>
        <ul className="aparencia__estados" aria-label="Estados que não mudam com o tema">
          {(Object.keys(ESTADOS_SEMANTICOS) as EstadoSemantico[]).map((k) => (
            <li key={k} className={`estado-sem estado-sem--${k}`}>
              <span aria-hidden="true">{ESTADOS_SEMANTICOS[k].icone}</span> {ESTADOS_SEMANTICOS[k].rotulo}
            </li>
          ))}
        </ul>
      </div>

      <div className="aparencia__acoes">
        <button type="button" className="botao-primario" onClick={() => void confirmar()} disabled={salvando || !alterado || !avaliacao.valida || !!bloqueioGravar}>
          {salvando ? 'Gravando…' : 'Confirmar e gravar'}
        </button>
        <button type="button" onClick={cancelar} disabled={!alterado && previa === null}>
          Cancelar
        </button>
        <button type="button" onClick={restaurarPadrao} disabled={!podeEditar || texto.toUpperCase() === COR_PRIMARIA_PADRAO}>
          Restaurar padrão
        </button>
      </div>
      {bloqueioGravar && (
        <p role="status" className="estado estado--alerta">
          ⚠ {bloqueioGravar}
        </p>
      )}
      {resultado && (
        <p role={resultado.tipo === 'erro' ? 'alert' : 'status'} className={`estado-sem estado-sem--${resultado.tipo}`}>
          <span aria-hidden="true">{ESTADOS_SEMANTICOS[resultado.tipo].icone}</span> {resultado.mensagem}
        </p>
      )}
    </section>
  );
}
