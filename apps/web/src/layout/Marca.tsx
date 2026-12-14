import { useUrlLogo } from '../logo/useLogo';

/**
 * Marca padrão do sistema, usada quando a loja não fornece arquivo próprio. Duas versões com a mesma proporção do
 * símbolo: completa (símbolo + nome) para cabeçalhos largos e tela de entrada, compacta (só o símbolo) para
 * cabeçalhos estreitos, barra do Mobile e ícone do aplicativo. Cores pela variável do tema, com `cor` fixa só no
 * ícone do aplicativo (public/icons/icon.svg).
 *
 * Com logotipo próprio da loja (LogoContext), a imagem da loja substitui o símbolo nas duas versões. Ela fica sobre uma
 * placa clara, porque o cabeçalho é escuro e o arquivo da loja pode ter traço escuro ou fundo transparente. A versão
 * compacta usa a mesma imagem em área quadrada, sem distorcer (object-fit: contain).
 */
export function Simbolo({ tamanho = 32, fundo = 'var(--cor-primaria)', traco = '#FFFFFF' }: { tamanho?: number; fundo?: string; traco?: string }) {
  return (
    <svg width={tamanho} height={tamanho} viewBox="0 0 64 64" role="img" aria-label="Mercadinho" focusable="false">
      <rect width="64" height="64" rx="14" fill={fundo} />
      <path d="M14 48V18h8l10 17 10-17h8v30h-7V31l-8 13h-6l-8-13v17z" fill={traco} />
    </svg>
  );
}

export function LogoDaLoja({ url, variante, nomeLoja, tamanho = 32 }: { url: string; variante: 'completa' | 'compacta'; nomeLoja?: string; tamanho?: number }) {
  return (
    <span className={variante === 'completa' ? 'marca marca--loja' : 'marca marca--loja marca--compacta'}>
      <span className="marca__placa" style={{ ['--logo-lado' as string]: `${tamanho}px` }}>
        <img className="marca__logo" src={url} alt={nomeLoja ? `Logotipo de ${nomeLoja}` : 'Logotipo da loja'} draggable={false} />
      </span>
      {variante === 'completa' && nomeLoja && (
        <span className="marca__nome">
          <strong>{nomeLoja}</strong>
        </span>
      )}
    </span>
  );
}

/** Marca padrão do sistema, sem olhar o logotipo da loja (a prévia da tela Aparência compara os dois). */
export function MarcaPadrao({ variante, nomeLoja }: { variante: 'completa' | 'compacta'; nomeLoja?: string }) {
  if (variante === 'compacta') return <Simbolo />;
  return (
    <span className="marca">
      <Simbolo />
      <span className="marca__nome">
        <strong>Mercadinho</strong>
        {nomeLoja && <small>{nomeLoja}</small>}
      </span>
    </span>
  );
}

export function Marca({ variante, nomeLoja }: { variante: 'completa' | 'compacta'; nomeLoja?: string }) {
  const url = useUrlLogo();
  return url ? <LogoDaLoja url={url} variante={variante} nomeLoja={nomeLoja} /> : <MarcaPadrao variante={variante} nomeLoja={nomeLoja} />;
}
