/** Janela de backup: envia os pedidos ao processo principal e mostra as respostas. */
import { ipcRenderer } from 'electron';

interface Resposta {
  erro?: string;
  mensagem?: string;
  estado?: string;
  caminho?: string;
}

window.addEventListener('DOMContentLoaded', () => {
  const el = <T extends Element>(id: string) => document.querySelector<T>(`#${id}`);
  const estado = el<HTMLElement>('estado');
  if (!estado) return;
  const aviso = el<HTMLElement>('aviso')!;
  const ok = el<HTMLElement>('ok')!;

  async function pedir(acao: string, dados?: unknown): Promise<Resposta> {
    const botoes = [...document.querySelectorAll('button')];
    aviso.textContent = '';
    ok.textContent = 'Aguarde…';
    botoes.forEach((b) => (b.disabled = true));
    try {
      const r = (await ipcRenderer.invoke('backup:pedir', acao, dados)) as Resposta;
      aviso.textContent = r.erro ? `✖ ${r.erro}` : '';
      ok.textContent = r.mensagem ? `✔ ${r.mensagem}` : '';
      if (r.estado) estado!.textContent = r.estado;
      return r;
    } finally {
      botoes.forEach((b) => (b.disabled = false));
    }
  }

  const escolher = (botao: string, saida: string, acao: string) =>
    el<HTMLButtonElement>(botao)!.addEventListener('click', () => void pedir(acao).then((r) => {
      if (r.caminho) el<HTMLOutputElement>(saida)!.value = r.caminho;
    }));
  escolher('pasta', 'destino', 'escolherPasta');
  escolher('arquivo', 'origem', 'escolherArquivo');
  el<HTMLButtonElement>('agora')!.addEventListener('click', () => void pedir('agora'));

  for (const id of ['configurar', 'restaurar']) {
    const formulario = el<HTMLFormElement>(id)!;
    formulario.addEventListener('submit', (evento) => {
      evento.preventDefault();
      const dados = Object.fromEntries(new FormData(formulario)) as Record<string, string>;
      if (id === 'configurar' && dados.frase !== dados.confirmacao) {
        aviso.textContent = '✖ As duas frases não são iguais.';
        return;
      }
      void pedir(id, dados).then((r) => {
        // Só as senhas: os caminhos escolhidos continuam à vista.
        if (!r.erro) formulario.querySelectorAll('input').forEach((campo) => (campo.value = ''));
      });
    });
  }

  void pedir('estado');
});
