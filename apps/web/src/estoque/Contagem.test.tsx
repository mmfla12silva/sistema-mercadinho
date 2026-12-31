import { ErroApi, type AjusteEstoque, type Produto } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { catalogoComReserva } from '../offline/catalogo';
import { armazenamentoMemoria } from '../offline/armazenamento';
import { useSincronizacao } from '../offline/sincronizacao';
import { Contagem, lerContagem } from './Contagem';

afterEach(cleanup);

const escopo = { lojaId: 'loja-1', usuarioId: 'u-1' };
const arroz: Produto = { id: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] };

function ajuste(chave: string): AjusteEstoque {
  return {
    id: 'a1', chaveOperacao: chave, tipo: 'CONTAGEM', status: 'PENDENTE', produtoId: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg',
    unidade: 'UN', saldoSistema: 10, quantidadeContada: 7, variacao: -3, saldoAtual: 10, motivo: 'm', solicitanteId: 'u-1', criadoEm: '2026-12-12T10:00:00Z',
  };
}

function cenario() {
  const registrarAjuste = vi.fn(async (d: { chaveOperacao: string }) => ajuste(d.chaveOperacao));
  const clientes = {
    catalogo: {
      porCodigo: vi.fn(async (c: string) => {
        if (c === arroz.sku || c === arroz.codigos[0]?.codigo) return arroz;
        throw new ErroApi(404, 'PRODUTO_NAO_ENCONTRADO', 'não achei');
      }),
      buscar: vi.fn(async () => [arroz]),
    },
    estoque: { registrarAjuste },
    sessao: vi.fn(async () => ({})),
  };
  const arm = armazenamentoMemoria();
  let n = 0;
  const gerarChave = () => `chave-${++n}`;
  function Tela({ online }: { online: boolean }) {
    const sync = useSincronizacao({ arm, escopo, token: 't', apiUrl: '', online, clientes });
    return sync ? <Contagem catalogo={clientes.catalogo} arm={arm} escopo={escopo} online={online} sync={sync} gerarChave={gerarChave} /> : <p>…</p>;
  }
  return { Tela, registrarAjuste, clientes, arm };
}

async function contar(codigo: string, quantidade: string) {
  fireEvent.change(await screen.findByLabelText(/Produto \(/), { target: { value: codigo } });
  fireEvent.click(screen.getByRole('button', { name: 'Buscar' }));
  await screen.findByText(/Contando: Arroz 5kg/);
  fireEvent.change(screen.getByLabelText(/Quantidade contada/), { target: { value: quantidade } });
}

describe('Contagem offline', () => {
  it('em modo avião consulta o catálogo salvo, guarda a contagem, sobrevive à recarga e envia uma vez ao reconectar', async () => {
    const { Tela, registrarAjuste, clientes } = cenario();
    // Com rede: carrega o catálogo no aparelho.
    const primeira = render(<Tela online />);
    await waitFor(() => expect(clientes.catalogo.buscar).toHaveBeenCalled());
    await waitFor(() => expect(screen.getByText(/catálogo de \d/)).toBeTruthy());
    primeira.unmount();

    // Modo avião: a fila aceita a contagem e nada é enviado.
    const offline = render(<Tela online={false} />);
    await contar('ARROZ5', '7');
    fireEvent.click(screen.getByRole('button', { name: 'Guardar contagem offline' }));
    expect(await screen.findByText(/Pendente de envio/)).toBeTruthy();
    expect(screen.getByText(/será enviada quando a conexão voltar/i)).toBeTruthy();
    expect(registrarAjuste).not.toHaveBeenCalled();
    offline.unmount();

    // Recarga ainda sem rede: a fila permanece.
    const recarregada = render(<Tela online={false} />);
    expect(await screen.findByText(/Pendente de envio/)).toBeTruthy();
    expect(screen.getByText(/1 pendente\(s\)/)).toBeTruthy();
    recarregada.unmount();

    // Conexão de volta: valida a sessão, envia com a chave original e mostra o retorno.
    render(<Tela online />);
    expect(await screen.findByText(/Enviada/)).toBeTruthy();
    expect(clientes.sessao).toHaveBeenCalled();
    expect(registrarAjuste).toHaveBeenCalledTimes(1);
    expect(registrarAjuste.mock.calls[0]?.[0]).toMatchObject({ chaveOperacao: expect.stringMatching(/^chave-\d+$/), produtoId: 'p1', quantidade: 7, tipo: 'CONTAGEM' });
    expect(screen.getByText(/aguardando aprovação/)).toBeTruthy();
    expect(screen.getByText(/0 pendente\(s\)/)).toBeTruthy();
  });

  it.each([502, 503, 504])('com a API parada (%i) busca no catálogo salvo e a contagem entra na fila local', async (status) => {
    const { Tela, registrarAjuste, clientes, arm } = cenario();
    // Com rede: carrega o catálogo no aparelho.
    const primeira = render(<Tela online />);
    await waitFor(() => expect(screen.getByText(/catálogo de \d/)).toBeTruthy());
    primeira.unmount();

    const falha = async (): Promise<never> => { throw new ErroApi(status, 'GATEWAY', `API respondeu ${status}`); };
    const aoFalharRede = vi.fn();
    const parada = catalogoComReserva({ porCodigo: falha, buscar: falha }, arm, escopo, undefined, { aoFalharRede });
    function TelaParada() {
      const sync = useSincronizacao({ arm, escopo, token: 't', apiUrl: '', online: false, clientes });
      return sync ? <Contagem catalogo={parada} arm={arm} escopo={escopo} online={false} sync={sync} gerarChave={() => 'chave-x'} /> : <p>…</p>;
    }
    render(<TelaParada />);
    await contar('ARROZ5', '7');
    expect(screen.queryByText(/API respondeu/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Guardar contagem offline' }));
    expect(await screen.findByText(/Pendente de envio/)).toBeTruthy();
    expect(registrarAjuste).not.toHaveBeenCalled();
    expect(aoFalharRede).toHaveBeenCalled();
  });

  it('401, 403 e 404 na busca não usam o catálogo salvo', async () => {
    const { Tela, arm, clientes } = cenario();
    const primeira = render(<Tela online />);
    await waitFor(() => expect(screen.getByText(/catálogo de \d/)).toBeTruthy());
    primeira.unmount();
    const negado = async (): Promise<never> => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão'); };
    const cat = catalogoComReserva({ porCodigo: negado, buscar: negado }, arm, escopo, undefined, { jaOffline: () => true });
    function TelaNegada() {
      const sync = useSincronizacao({ arm, escopo, token: 't', apiUrl: '', online: false, clientes });
      return sync ? <Contagem catalogo={cat} arm={arm} escopo={escopo} online={false} sync={sync} gerarChave={() => 'chave-y'} /> : <p>…</p>;
    }
    render(<TelaNegada />);
    fireEvent.change(await screen.findByLabelText(/Produto \(/), { target: { value: 'ARROZ5' } });
    fireEvent.click(screen.getByRole('button', { name: 'Buscar' }));
    expect(await screen.findByText(/Sem permissão/)).toBeTruthy();
    expect(screen.queryByText(/Contando: Arroz 5kg/)).toBeNull();
  });

  it('sessão revogada ao reconectar não envia e mantém a contagem pendente', async () => {
    const { Tela, registrarAjuste, clientes } = cenario();
    const off = render(<Tela online={false} />);
    await contar('ARROZ5', '4');
    fireEvent.click(screen.getByRole('button', { name: 'Guardar contagem offline' }));
    await screen.findByText(/Pendente de envio/);
    off.unmount();

    clientes.sessao.mockRejectedValueOnce(new ErroApi(401, 'NAO_AUTENTICADO', 'Sessão inválida'));
    render(<Tela online />);
    expect(await screen.findByText(/Sessão encerrada ou revogada/)).toBeTruthy();
    expect(registrarAjuste).not.toHaveBeenCalled();
    expect(screen.getByText(/Pendente de envio/)).toBeTruthy();
  });

  it('rejeição da API fica visível, com a mensagem, e permite descartar', async () => {
    const { Tela, registrarAjuste } = cenario();
    registrarAjuste.mockRejectedValueOnce(new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão para contar'));
    render(<Tela online />);
    await contar('ARROZ5', '2');
    fireEvent.click(screen.getByRole('button', { name: 'Registrar contagem' }));
    expect(await screen.findByText(/Sem permissão para contar/)).toBeTruthy();
    expect(screen.getByText(/✖ Sem permissão/)).toBeTruthy();
    // Um toque sozinho não apaga: pede confirmação, e desistir mantém a contagem.
    fireEvent.click(screen.getByRole('button', { name: 'Descartar' }));
    const janela = screen.getByRole('dialog', { name: 'Descartar contagem?' });
    expect(janela.textContent).toContain('Arroz 5kg');
    fireEvent.click(screen.getByRole('button', { name: 'Manter na fila' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByText(/✖ Sem permissão/)).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Descartar' }));
    fireEvent.click(screen.getByRole('button', { name: 'Descartar contagem' }));
    await waitFor(() => expect(screen.getByText('Nenhuma contagem na fila.')).toBeTruthy());
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    // A janela fecha e só então o foco vai para a fila (o botão de origem já não existe).
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole('heading', { name: 'Fila de contagens' })));
  });

  it('o rascunho em preenchimento sobrevive à recarga', async () => {
    const { Tela } = cenario();
    const a = render(<Tela online={false} />);
    fireEvent.change(await screen.findByLabelText(/Quantidade contada/), { target: { value: '12' } });
    fireEvent.change(screen.getByLabelText(/Motivo/), { target: { value: 'Conferência da gôndola' } });
    await waitFor(() => expect((screen.getByLabelText(/Quantidade contada/) as HTMLInputElement).value).toBe('12'));
    a.unmount();
    render(<Tela online={false} />);
    await waitFor(() => expect((screen.getByLabelText(/Quantidade contada/) as HTMLInputElement).value).toBe('12'));
    expect((screen.getByLabelText(/Motivo/) as HTMLInputElement).value).toBe('Conferência da gôndola');
  });

  it('valida a quantidade antes de enfileirar', async () => {
    const { Tela } = cenario();
    render(<Tela online />);
    await contar('ARROZ5', '2,5');
    fireEvent.click(screen.getByRole('button', { name: 'Registrar contagem' }));
    expect(await screen.findByText(/quantidade inteira/)).toBeTruthy();
    expect(screen.getByText('Nenhuma contagem na fila.')).toBeTruthy();
  });

  it('aceita zero e recusa valores inválidos', () => {
    expect(lerContagem('0', 'UN')).toBe(0);
    expect(lerContagem('0,0', 'KG')).toBe(0);
    expect(lerContagem('1,250', 'KG')).toBe(1.25);
    expect(lerContagem('1,5', 'UN')).toBeNull();
    expect(lerContagem('-1', 'UN')).toBeNull();
    expect(lerContagem('abc', 'UN')).toBeNull();
  });
});
