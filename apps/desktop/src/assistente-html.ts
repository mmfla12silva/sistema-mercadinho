/** Telas de primeira configuração e de inicialização. Sem script na página: o preload cuida do formulário. */
const base = (titulo: string, corpo: string) => `<!doctype html><html lang="pt-BR"><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<title>${titulo}</title><style>
  :root { color-scheme: light; }
  * { box-sizing: border-box; }
  body { margin: 0; padding: 24px 28px; font: 15px/1.45 "Segoe UI", system-ui, sans-serif; color: #14211f; background: #f4f0e4; }
  h1 { margin: 0 0 6px; font-size: 21px; }
  h2 { margin: 18px 0 8px; font-size: 15px; }
  p { margin: 0 0 10px; }
  label { display: block; margin-bottom: 10px; font-weight: 600; }
  input { display: block; width: 100%; min-height: 40px; margin-top: 4px; padding: 6px 10px; font: inherit;
    border: 1px solid #5f6b68; border-radius: 8px; background: #fff; }
  small { display: block; font-weight: 400; color: #45524f; }
  summary { cursor: pointer; margin-bottom: 10px; }
  button { width: 100%; min-height: 44px; font: inherit; font-weight: 600; color: #fff; background: #0f766e;
    border: 0; border-radius: 8px; cursor: pointer; }
  button:disabled { background: #6b7a77; cursor: default; }
  button.secundario { color: #0f766e; background: #fff; border: 1px solid #0f766e; }
  output { display: block; margin: 0 0 8px; overflow-wrap: anywhere; }
  section { margin-bottom: 8px; padding-bottom: 14px; border-bottom: 1px solid #c9c3b2; }
  section:last-of-type { border-bottom: 0; }
  form button, section > button { margin-top: 4px; }
  #estado { padding: 10px 12px; border: 1px solid #5f6b68; border-radius: 8px; background: #fff; white-space: pre-line; }
  .rodape { position: sticky; bottom: 0; margin: 0 -28px -24px; padding: 8px 28px 16px; background: #f4f0e4; }
  :focus-visible { outline: 3px solid #b45309; outline-offset: 2px; }
  #aviso:not(:empty) { margin: 0 0 8px; padding: 10px 12px; border: 2px solid #9f1239; border-radius: 8px; background: #fff; }
</style></head><body>${corpo}</body></html>`;

export const HTML_CONFIGURACAO = base('Primeira configuração', `
<h1>Primeira configuração</h1>
<p>O sistema vai criar o banco de dados neste computador. O PostgreSQL 16 ou superior precisa estar instalado.</p>
<form id="formulario" novalidate>
  <h2>Banco de dados</h2>
  <label>Senha do administrador do PostgreSQL
    <small>A escolhida ao instalar o PostgreSQL (usuário postgres). Não fica guardada.</small>
    <input name="senhaPostgres" type="password" autocomplete="off" autofocus></label>
  <details>
    <summary>Porta e instalação anterior</summary>
    <label>Porta do PostgreSQL<input name="porta" type="number" value="5432" min="1" max="65535"></label>
    <label>Senha do usuário mercadinho
      <small>Preencha só se o Mercadinho já foi instalado neste PostgreSQL.</small>
      <input name="senhaBanco" type="password" autocomplete="off"></label>
  </details>
  <h2>Loja e primeiro acesso</h2>
  <label>Nome da loja<input name="loja" maxlength="120" value="Mercadinho"></label>
  <label>Seu nome<input name="nome" maxlength="120" value="Administrador"></label>
  <label>E-mail para entrar<input name="email" type="email" value="admin@mercadinho.local"></label>
  <label>Senha para entrar<small>De 10 a 72 caracteres.</small><input name="senha" type="password" autocomplete="new-password"></label>
  <label>Repita a senha<input name="confirmacao" type="password" autocomplete="new-password"></label>
  <p><small>Se o banco já tiver usuários, o acesso continua sendo o que já existia.</small></p>
  <div class="rodape">
    <div id="aviso" role="alert"></div>
    <button type="submit">Criar banco e continuar</button>
  </div>
</form>`);

export const HTML_INICIANDO = base('Iniciando', `
<h1>Iniciando o sistema…</h1>
<p role="status">Preparando o banco de dados. Na primeira vez ou depois de uma atualização, pode levar até dois minutos.</p>`);

export const HTML_BACKUP = base('Backup e restauração', `
<h1>Backup e restauração</h1>
<p id="estado" role="status">Lendo a configuração…</p>
<section>
  <h2>Cópias automáticas</h2>
  <p><small>Uma por dia com o sistema aberto e uma antes de cada atualização. Escolha um pendrive, outro disco ou uma pasta sincronizada com a nuvem.</small></p>
  <form id="configurar" novalidate>
    <button type="button" class="secundario" id="pasta">Escolher pasta…</button>
    <output id="destino">Nenhuma pasta escolhida.</output>
    <label>Frase do backup
      <small>Pelo menos 16 caracteres. Anote e guarde fora deste computador: sem ela a cópia não abre.</small>
      <input name="frase" type="password" autocomplete="new-password"></label>
    <label>Repita a frase<input name="confirmacao" type="password" autocomplete="new-password"></label>
    <button type="submit">Salvar e fazer a primeira cópia</button>
  </form>
  <button type="button" class="secundario" id="agora">Fazer cópia agora</button>
</section>
<section>
  <h2>Restaurar uma cópia</h2>
  <p><small>A cópia vai para um banco novo e é conferida. O banco em uso não é apagado.</small></p>
  <form id="restaurar" novalidate>
    <button type="button" class="secundario" id="arquivo">Escolher arquivo…</button>
    <output id="origem">Nenhum arquivo escolhido.</output>
    <label>Frase daquela cópia<input name="frase" type="password" autocomplete="off"></label>
    <label>Senha do administrador do PostgreSQL<small>Usuário postgres. Não fica guardada.</small><input name="senhaPostgres" type="password" autocomplete="off"></label>
    <button type="submit">Restaurar e conferir</button>
  </form>
</section>
<div class="rodape">
  <div id="aviso" role="alert"></div>
  <div id="ok" role="status"></div>
</div>`);
