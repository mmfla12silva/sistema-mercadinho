import { ErroApi } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Marca } from '../layout/Marca';
import { LogoLoja } from './LogoLoja';
import { LogoContext, urlDoLogoVigente, type LogoVigente } from './useLogo';

afterEach(cleanup);

const PNG_B64 = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/q842iQAAAABJRU5ErkJggg==';
const padrao: LogoVigente = { versao: 0, tipo: null, dados: null, origem: 'padrao' };

function arquivo(conteudo: string | Uint8Array, nome: string, tipo: string) {
  return new File([conteudo as BlobPart], nome, { type: tipo });
}

function Tela({ salvar, restaurar = async () => padrao, recarregar = async () => undefined, inicial = padrao, podeEditar = true, online = true }: {
  salvar?: (tipo: 'image/png' | 'image/svg+xml', dados: string) => Promise<LogoVigente>;
  restaurar?: () => Promise<LogoVigente>;
  recarregar?: () => Promise<void>;
  inicial?: LogoVigente;
  podeEditar?: boolean;
  online?: boolean;
}) {
  const [vigente, setVigente] = useState(inicial);
  return (
    <LogoContext.Provider value={urlDoLogoVigente(vigente)}>
      <LogoLoja
        nomeLoja="Loja Piloto"
        vigente={vigente}
        salvar={async (t, d) => {
          const novo = await (salvar ?? (async () => ({ versao: vigente.versao + 1, tipo: t, dados: d, origem: 'api' as const })))(t, d);
          setVigente(novo);
          return novo;
        }}
        restaurarPadrao={async () => {
          const novo = await restaurar();
          setVigente(novo);
          return novo;
        }}
        recarregar={recarregar}
        podeEditar={podeEditar}
        online={online}
      />
      <Marca variante="compacta" nomeLoja="Loja Piloto" />
    </LogoContext.Provider>
  );
}

const escolher = (a: File) => fireEvent.change(screen.getByLabelText(/Arquivo do logotipo/), { target: { files: [a] } });
const confirmar = () => screen.getByRole('button', { name: 'Confirmar e gravar logotipo' });

describe('logotipo da loja (Aparência)', () => {
  it('sem arquivo usa a marca padrão nas versões completa e compacta', () => {
    render(<Tela />);
    expect(screen.getByTestId('origem-logo').textContent).toContain('marca padrão');
    expect(document.querySelector('.marca__logo')).toBeNull();
    expect((confirmar() as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole('button', { name: 'Restaurar marca padrão' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('mostra a prévia do arquivo escolhido sem gravar, nas duas versões e nos dois fundos', async () => {
    const salvar = vi.fn();
    render(<Tela salvar={salvar} />);
    escolher(arquivo(Uint8Array.from(atob(PNG_B64), (c) => c.charCodeAt(0)), 'logo.png', 'image/png'));
    await waitFor(() => expect(screen.getByText(/Prévia de logo.png/)).toBeTruthy());
    const amostras = document.querySelectorAll('.logo-loja__amostra .marca__logo');
    expect(amostras).toHaveLength(4); // completo e compacto, sobre o fundo do cabeçalho e sobre o da entrada
    expect(amostras[0]?.getAttribute('src')).toBe(`data:image/png;base64,${PNG_B64}`);
    expect(salvar).not.toHaveBeenCalled();
    // o cabeçalho (Marca) ainda mostra o que está gravado
    expect(document.querySelectorAll('.marca__logo')).toHaveLength(4);
    expect((confirmar() as HTMLButtonElement).disabled).toBe(false);
  });

  it('Confirmar grava uma vez e a marca da loja passa a valer; Cancelar descarta a escolha', async () => {
    const salvar = vi.fn(async (tipo: 'image/png' | 'image/svg+xml', dados: string) => ({ versao: 1, tipo, dados, origem: 'api' as const }));
    render(<Tela salvar={salvar} />);
    escolher(arquivo('<svg xmlns="http://www.w3.org/2000/svg"/>', 'logo.svg', 'image/svg+xml'));
    await waitFor(() => expect((confirmar() as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(screen.getByRole('button', { name: 'Cancelar logotipo' }));
    expect(screen.getByText(/Continua o logotipo salvo/)).toBeTruthy();
    expect((confirmar() as HTMLButtonElement).disabled).toBe(true);
    escolher(arquivo('<svg xmlns="http://www.w3.org/2000/svg"/>', 'logo.svg', 'image/svg+xml'));
    await waitFor(() => expect((confirmar() as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(confirmar());
    await waitFor(() => expect(screen.getByText(/Logotipo gravado \(versão 1\)/)).toBeTruthy());
    expect(salvar).toHaveBeenCalledTimes(1);
    expect(salvar.mock.calls[0]?.[0]).toBe('image/svg+xml');
    expect(atob(salvar.mock.calls[0]![1])).toContain('<svg');
    expect(screen.getByTestId('origem-logo').textContent).toContain('SVG');
    // a marca (compacta) do cabeçalho agora usa o arquivo da loja
    expect(document.querySelector('.marca--compacta .marca__logo')?.getAttribute('src')).toContain('data:image/svg+xml;base64,');
  });

  it('recusa outro tipo e arquivo grande, com o motivo e sem prévia', async () => {
    render(<Tela />);
    escolher(arquivo('x', 'foto.jpg', 'image/jpeg'));
    expect((await screen.findByRole('alert')).textContent).toContain('PNG ou SVG');
    cleanup();
    render(<Tela />);
    const grande = arquivo('x', 'grande.png', 'image/png');
    Object.defineProperty(grande, 'size', { value: 600 * 1024 });
    escolher(grande);
    expect((await screen.findByRole('alert')).textContent).toContain('512 KB');
    expect((confirmar() as HTMLButtonElement).disabled).toBe(true);
  });

  it('mostra o motivo da API quando recusa o arquivo (ex.: SVG com script)', async () => {
    const salvar = vi.fn().mockRejectedValue(new ErroApi(400, 'LOGO_SVG_INSEGURO', 'O SVG contém um recurso não permitido.'));
    render(<Tela salvar={salvar} />);
    escolher(arquivo('<svg/>', 'logo.svg', 'image/svg+xml'));
    await waitFor(() => expect((confirmar() as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(confirmar());
    expect((await screen.findByRole('alert')).textContent).toContain('recurso não permitido');
  });

  it('conflito de versão recarrega e pede para escolher de novo', async () => {
    const recarregar = vi.fn(async () => undefined);
    const salvar = vi.fn().mockRejectedValue(new ErroApi(409, 'VERSAO_DESATUALIZADA', 'x'));
    render(<Tela salvar={salvar} recarregar={recarregar} />);
    escolher(arquivo('<svg/>', 'logo.svg', 'image/svg+xml'));
    await waitFor(() => expect((confirmar() as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(confirmar());
    expect((await screen.findByRole('alert')).textContent).toContain('Outra pessoa alterou o logotipo');
    expect(recarregar).toHaveBeenCalled();
  });

  it('Restaurar marca padrão passa por prévia e confirmação', async () => {
    const restaurar = vi.fn(async () => ({ ...padrao, versao: 3 }));
    render(<Tela inicial={{ versao: 2, tipo: 'image/png', dados: PNG_B64, origem: 'api' }} restaurar={restaurar} />);
    fireEvent.click(screen.getByRole('button', { name: 'Restaurar marca padrão' }));
    expect(screen.getByText(/Marca padrão em prévia/)).toBeTruthy();
    expect(restaurar).not.toHaveBeenCalled();
    fireEvent.click(confirmar());
    await waitFor(() => expect(screen.getByText(/Marca padrão restaurada \(versão 3\)/)).toBeTruthy());
    expect(restaurar).toHaveBeenCalledTimes(1);
    expect(document.querySelector('.marca__logo')).toBeNull();
  });

  it('sem permissão ou sem conexão não deixa gravar e explica', async () => {
    render(<Tela podeEditar={false} />);
    expect(screen.getByText(/Seu perfil não pode alterar o logotipo/)).toBeTruthy();
    expect((screen.getByLabelText(/Arquivo do logotipo/) as HTMLButtonElement).disabled).toBe(true);
    cleanup();
    render(<Tela online={false} />);
    escolher(arquivo('<svg/>', 'logo.svg', 'image/svg+xml'));
    await waitFor(() => expect(screen.getByText(/Prévia de logo.svg/)).toBeTruthy());
    expect((confirmar() as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText(/exige conexão com a API/)).toBeTruthy();
  });
});
