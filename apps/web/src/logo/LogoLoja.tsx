import { avaliarArquivoLogo, ehTipoLogo, ErroApi, ESTADOS_SEMANTICOS, LOGO_TAMANHO_MAXIMO, urlDoLogo, type EstadoSemantico, type LogoTipo } from '@mercadinho/contracts';
import { useId, useState } from 'react';
import { LogoDaLoja, MarcaPadrao } from '../layout/Marca';
import { ehConflito } from '../tema/useTema';
import type { LogoVigente } from './useLogo';

const rotuloOrigem = { api: 'gravado na loja', local: 'cópia deste aparelho (sem confirmação da API)', padrao: 'marca padrão do sistema' } as const;

/** Escolhido na tela e ainda não gravado: um arquivo ou a volta à marca padrão. */
type Pendente = { tipo: 'arquivo'; mime: LogoTipo; dados: string; nome: string } | { tipo: 'padrao' };

function paraBase64(bytes: Uint8Array): string {
  let bruto = '';
  for (let i = 0; i < bytes.length; i += 0x8000) bruto += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(bruto);
}

/** FileReader funciona em todos os navegadores e no Electron; File.arrayBuffer() falta em ambientes mais antigos. */
function lerBytes(a: File): Promise<Uint8Array> {
  return new Promise((resolve, reject) => {
    const leitor = new FileReader();
    leitor.onload = () => resolve(new Uint8Array(leitor.result as ArrayBuffer));
    leitor.onerror = () => reject(leitor.error ?? new Error('Falha ao ler o arquivo.'));
    leitor.readAsArrayBuffer(a);
  });
}

/** O tipo declarado pelo navegador falta em alguns sistemas; a extensão completa o caso. */
function tipoDoArquivo(a: File): string {
  if (a.type) return a.type;
  const nome = a.name.toLowerCase();
  return nome.endsWith('.png') ? 'image/png' : nome.endsWith('.svg') ? 'image/svg+xml' : '';
}

/**
 * Configurações → Aparência → Logotipo da loja. Quem tem LOJA_CONFIGURAR escolhe um PNG ou SVG (até 512 KB), vê a
 * versão completa e a compacta sobre o fundo escuro do cabeçalho e sobre o fundo claro, e só então confirma. Pode
 * cancelar ou voltar à marca padrão (também com confirmação). A API valida o arquivo de novo e decide.
 */
export function LogoLoja({ nomeLoja, vigente, salvar, restaurarPadrao, recarregar, podeEditar, online }: {
  nomeLoja: string;
  vigente: LogoVigente;
  salvar: (tipo: LogoTipo, dados: string) => Promise<LogoVigente>;
  restaurarPadrao: () => Promise<LogoVigente>;
  recarregar: () => Promise<void>;
  podeEditar: boolean;
  online: boolean;
}) {
  const idArquivo = useId();
  const [pendente, setPendente] = useState<Pendente | null>(null);
  const [salvando, setSalvando] = useState(false);
  const [resultado, setResultado] = useState<{ tipo: EstadoSemantico; mensagem: string } | null>(null);

  const urlPendente = pendente?.tipo === 'arquivo' ? urlDoLogo({ tipo: pendente.mime, dados: pendente.dados }) : null;
  const urlVigente = urlDoLogo(vigente);
  // o que as amostras mostram: a escolha em prévia, ou o que está gravado
  const urlAmostra = pendente ? urlPendente : urlVigente;
  const usaPadrao = pendente ? pendente.tipo === 'padrao' : !urlVigente;

  async function escolher(arquivo: File | undefined) {
    setResultado(null);
    if (!arquivo) return;
    const mime = tipoDoArquivo(arquivo);
    const a = avaliarArquivoLogo({ tipo: mime, tamanho: arquivo.size });
    if (!a.valido) {
      setPendente(null);
      return setResultado({ tipo: 'erro', mensagem: a.motivo });
    }
    if (!ehTipoLogo(mime)) return;
    try {
      const dados = paraBase64(await lerBytes(arquivo));
      setPendente({ tipo: 'arquivo', mime, dados, nome: arquivo.name });
    } catch {
      setPendente(null);
      setResultado({ tipo: 'erro', mensagem: 'Não foi possível ler o arquivo escolhido.' });
    }
  }

  function cancelar() {
    setPendente(null);
    setResultado({ tipo: 'alerta', mensagem: 'Alteração cancelada. Continua o logotipo salvo.' });
  }

  async function confirmar() {
    if (!pendente) return;
    setSalvando(true);
    setResultado(null);
    try {
      const novo = pendente.tipo === 'arquivo' ? await salvar(pendente.mime, pendente.dados) : await restaurarPadrao();
      setPendente(null);
      setResultado({
        tipo: 'sucesso',
        mensagem: novo.tipo ? `Logotipo gravado (versão ${novo.versao}). Os quatro canais carregam este arquivo.` : `Marca padrão restaurada (versão ${novo.versao}).`,
      });
    } catch (e) {
      if (ehConflito(e)) {
        await recarregar().catch(() => undefined);
        setPendente(null);
        setResultado({ tipo: 'erro', mensagem: 'Outra pessoa alterou o logotipo. A versão atual foi carregada; escolha o arquivo de novo se ainda for preciso.' });
      } else {
        setResultado({ tipo: 'erro', mensagem: e instanceof ErroApi ? e.message : e instanceof Error ? e.message : 'Não foi possível gravar o logotipo.' });
      }
    } finally {
      setSalvando(false);
    }
  }

  const bloqueio = !podeEditar ? 'Seu perfil não pode alterar o logotipo da loja.' : !online ? 'Gravar o logotipo exige conexão com a API.' : null;
  const marca = (variante: 'completa' | 'compacta') =>
    urlAmostra ? <LogoDaLoja url={urlAmostra} variante={variante} nomeLoja={nomeLoja} /> : <MarcaPadrao variante={variante} nomeLoja={nomeLoja} />;

  return (
    <section className="aparencia logo-loja" aria-labelledby="titulo-logo-loja">
      <h3 id="titulo-logo-loja">Logotipo da loja</h3>
      <p className="aparencia__origem" data-testid="origem-logo">
        Em uso: <strong>{vigente.tipo ? (vigente.tipo === 'image/png' ? 'PNG' : 'SVG') : 'marca padrão'}</strong> ({rotuloOrigem[vigente.origem]}, versão {vigente.versao})
      </p>
      <div className="aparencia__campos">
        <label htmlFor={idArquivo}>Arquivo do logotipo (PNG ou SVG, até {LOGO_TAMANHO_MAXIMO / 1024} KB)</label>
        <input
          id={idArquivo}
          type="file"
          accept="image/png,image/svg+xml,.png,.svg"
          disabled={!podeEditar || salvando}
          onChange={(e) => {
            void escolher(e.target.files?.[0]);
            e.target.value = '';
          }}
        />
        <p className="aparencia__ajuda">
          Sem arquivo, a loja usa a marca padrão. A versão compacta é a mesma imagem em área quadrada, sem distorcer; prefira um logotipo que
          fique legível em tamanho pequeno. SVG com script, evento ou link externo é recusado.
        </p>
      </div>

      <div className="logo-loja__amostras" aria-label="Prévia do logotipo">
        <div className="logo-loja__amostra logo-loja__amostra--escura">
          <small>Cabeçalho (fundo escuro), completo</small>
          {marca('completa')}
          <small>Compacto</small>
          {marca('compacta')}
        </div>
        <div className="logo-loja__amostra logo-loja__amostra--clara">
          <small>Entrada (fundo claro), completo</small>
          {marca('completa')}
          <small>Compacto</small>
          {marca('compacta')}
        </div>
      </div>
      {pendente && (
        <p role="status" className="estado estado--alerta">
          ⚠ {pendente.tipo === 'arquivo' ? `Prévia de ${pendente.nome}.` : 'Marca padrão em prévia.'} Confirme para gravar na loja.
        </p>
      )}

      <div className="logo-loja__acoes">
        <button type="button" className="botao-primario" onClick={() => void confirmar()} disabled={salvando || !pendente || !!bloqueio}>
          {salvando ? 'Gravando…' : 'Confirmar e gravar logotipo'}
        </button>
        <button type="button" onClick={cancelar} disabled={!pendente || salvando}>
          Cancelar logotipo
        </button>
        <button type="button" onClick={() => { setResultado(null); setPendente({ tipo: 'padrao' }); }} disabled={!podeEditar || salvando || usaPadrao}>
          Restaurar marca padrão
        </button>
      </div>
      {bloqueio && (
        <p role="status" className="estado estado--alerta">
          ⚠ {bloqueio}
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
