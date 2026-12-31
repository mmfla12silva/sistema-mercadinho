/** Formulário da primeira configuração: só envia os campos ao processo principal e mostra a resposta. */
import { ipcRenderer } from 'electron';

window.addEventListener('DOMContentLoaded', () => {
  const formulario = document.querySelector<HTMLFormElement>('#formulario');
  if (!formulario) return;
  const aviso = document.querySelector('#aviso')!;
  const botao = formulario.querySelector('button')!;
  const rotulo = botao.textContent;
  formulario.addEventListener('submit', (evento) => {
    evento.preventDefault();
    const dados = Object.fromEntries(new FormData(formulario)) as Record<string, string>;
    aviso.textContent = '';
    if (dados.senha !== dados.confirmacao) {
      aviso.textContent = '✖ As duas senhas de entrada não são iguais.';
      return;
    }
    botao.disabled = true;
    botao.textContent = 'Criando o banco…';
    void ipcRenderer.invoke('assistente:configurar', dados).then((erro: string | null) => {
      if (erro === null) return; // o processo principal fecha a janela
      aviso.textContent = `✖ ${erro}`;
      botao.disabled = false;
      botao.textContent = rotulo;
    });
  });
});
