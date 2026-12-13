# Implantação, atualização e retorno de versão (OPS-02, #31)

Plano, procedimentos e registros da virada do piloto. O que é **comprovável por código** (implantar, falhar, voltar e
conferir que os dados sobreviveram) está automatizado em `ops/` e é ensaiado em ambiente descartável. O que depende de
**pessoas, aparelhos ou decisão da loja** (treinar operadores, simular a virada com a equipe, escolher onde hospedar)
fica aqui como roteiro com campos de registro **em branco (pendente)**. Nada nesta página é aceite: aceite é a data, o
nome e o resultado escritos por quem executou.

## 1. Estado das dependências (conferido em 2026-12-13)

| Card | Situação | Efeito neste plano |
|---|---|---|
| #4 BASE-01 | Fechado | Pipeline de build e testes existe (`.github/workflows/ci.yml`) |
| #18 OPS-01 | Entregue (PR #56); card aberto | Backup criptografado, cópia isolada e restauração verificável são a base do retorno de último recurso |
| #19 MIG-01 | Fechado | A carga inicial roda em simulação antes de confirmar (seção 6) |
| #21 DESK-01 | Card aberto; o instalador Windows já sai da pipeline | Distribuição do Desktop depende de #22 e #23 para o PDV completo |
| #30 PDV-04 | Aberto | **A política de contingência de venda offline ainda não existe.** O ensaio cobre a idempotência das operações pendentes, não a política |

## 2. Ambientes

| Ambiente | Para quê | Como sobe |
|---|---|---|
| Desenvolvimento | Trabalho diário | `docker compose up -d --build --wait` |
| Ensaio (descartável) | Ensaiar implantação e retorno e treinar operadores | `.\ops\ensaio-virada.ps1` (projeto Compose `mercadinho-ensaio`, portas 58080/58081/55432; não toca no ambiente de desenvolvimento) |
| Homologação | Aceite por área e ensaio de restauração (`docs/homologacao-piloto.md`) | **Pendente:** servidor e responsável a definir (pendência 1, seção 11) |
| Produção | Loja piloto | **Pendente:** onde hospedar (servidor da loja ou nuvem) é decisão da operação (pendência 1) |

Os três ambientes usam as mesmas imagens e o mesmo `docker-compose.yml`; mudam só o `.env` (fora do Git) e o
`API_IMAGE`/`WEB_IMAGE`. Credenciais de cada ambiente são distintas e nunca vão para o Git, para logs ou para evidências.

## 3. O que é publicado e como se versiona

| Artefato | Origem | Versão | Retorno |
|---|---|---|---|
| API | Imagem `mercadinho-api:<versão>` (`apps/api/Dockerfile`) | Etiqueta exata (versão ou SHA do commit); **nunca `latest`** | Subir a etiqueta anterior (`ops/retornar-versao.ps1`) |
| Web/PWA | Imagem `mercadinho-web:<versão>` (`apps/web/Dockerfile`, nginx com proxy de `/api` na mesma origem) | Mesma etiqueta da API | Subir a etiqueta anterior; `sw.js` e `index.html` não ficam em cache, então o aparelho recebe a versão que estiver no ar, inclusive a anterior |
| Desktop | Instalador Windows (`npm run dist -w @mercadinho/desktop`), artefato `instalador-windows` do CI | Versão do `package.json` | Reinstalar o instalador anterior (**não ensaiado por código**, passo manual na seção 8) |
| Mobile | Build React Native (Android prioritário) | Versão do app | Republicar a build anterior (**canal de distribuição ainda não definido**, pendência 2) |

**Regra de compatibilidade entre versões.** Aparelhos atualizam em momentos diferentes e o retorno volta a API sem
voltar o banco. Por isso: (a) a API da versão N aceita os clientes da versão N-1; (b) o esquema da versão N é utilizável
pela API da versão N-1.

## 4. Regras para migrações (expandir antes de contrair)

Flyway só anda para frente. O retorno de versão **não desfaz migrações**; ele funciona porque a versão anterior roda
sobre o esquema novo (o Flyway ignora migrações "futuras" que ela não conhece, e o ensaio comprova isto).

1. Uma migração publicada nunca é editada: mudou, vira migração nova.
2. Numa versão, só **expandir**: tabelas novas, colunas opcionais (ou com `DEFAULT`), índices.
3. **Contrair** (apagar coluna, renomear, apertar restrição) só numa versão posterior, depois que nenhuma versão em uso lê
   a estrutura antiga.
4. `ops/verificar-migracoes.ps1` roda no CI dos PRs e bloqueia DROP, RENAME, mudança de tipo e `NOT NULL` sem `DEFAULT`.
   Se a mudança for segura para o retorno, o arquivo ganha `-- retorno-compativel: <motivo>` e a revisão decide.
5. Migração com dados existentes é validada em banco isolado antes da virada (seção 6, passo 5).

## 5. Papéis e responsáveis

Preencha antes de ensaiar com a equipe. Sem nome e contato, o gatilho de retorno não tem quem o acione.

| Papel | Faz | Responsável | Contato |
|---|---|---|---|
| Responsável pela implantação | Executa o plano, decide a virada e o retorno | _pendente_ | _pendente_ |
| Responsável técnico (plantão) | Diagnostica falha, restaura backup | _pendente_ | _pendente_ |
| Responsável da loja | Autoriza a janela, suspende a venda nos terminais, confirma a contagem física | _pendente_ | _pendente_ |
| Responsável fiscal | Valida o cenário fiscal aplicável (`homologacao-fiscal.md`) | _pendente_ | _pendente_ |
| Guardião do cofre | Mantém `BACKUP_PASSPHRASE` e credenciais fora do servidor | _pendente_ | _pendente_ |

## 6. Plano de implantação (produção e homologação)

**Janela:** fora do expediente, combinada com a loja. **Pré-requisitos (go/no-go):** `docs/homologacao-piloto.md`,
seção 7; ensaio de virada mais recente em `ops/registro-ensaios-virada.md` com resultado OK; imagem da versão anterior
guardada no servidor.

1. **Congelar.** Responsável da loja confirma que os turnos estão fechados e a venda nova suspensa nos terminais.
2. **Construir e etiquetar** as imagens da versão (`docker build -t mercadinho-api:<versão> apps/api`;
   `docker build -f apps/web/Dockerfile -t mercadinho-web:<versão> .`). O CI já provou build, testes e migrações.
3. **Primeira implantação (banco vazio):** `API_IMAGE=mercadinho-api:<versão> docker compose up -d --no-build --wait db api`;
   conferir `/api/v1/saude`; trocar a senha do administrador inicial; criar usuários por perfil. Não há versão anterior:
   o "retorno" é desligar a API e reiniciar a implantação com um banco limpo; nenhum dado de loja existe ainda.
4. **Atualização (banco com dados):** `.\ops\implantar.ps1 -Imagem mercadinho-api:<versão>`. O roteiro faz o backup
   criptografado, registra esquema e marcadores (vendas, estoque, caixa), sobe a nova versão sem reconstruir, espera a
   saúde, confere os dados e **volta sozinho** se algo falhar (seção 7).
5. **Carga inicial (#19):** rodar em simulação, comparar com a contagem física por amostragem e só então confirmar.
6. **Verificar depois do deploy:** `/api/v1/saude` UP/UP; `.\ops\smoke-piloto.ps1 -PermitirNaoLocal` **somente em
   homologação** (cria dados sintéticos: nunca em produção); em produção, abrir o primeiro turno acompanhado e fazer uma
   venda real de baixo valor conferida por quem a fez.
7. **Publicar Web/PWA:** `WEB_IMAGE=mercadinho-web:<versão> docker compose --profile web up -d --no-build web`.
8. **Clientes:** distribuir o instalador Desktop e a build Mobile da mesma versão. Aparelhos que ainda estiverem na versão
   anterior continuam funcionando (regra de compatibilidade, seção 3).
9. **Liberar** a venda e registrar na seção 10 a hora, a versão e o responsável.

## 7. Gatilhos de retorno

Qualquer um dos itens abaixo, **e o responsável pela implantação decide**; os dois primeiros o roteiro aciona sozinho.

| Gatilho | Quem detecta |
|---|---|
| API não fica saudável no prazo (120 s por padrão) ou o contêiner encerra (inclui migração que falha) | `ops/implantar.ps1` |
| Alguma contagem de vendas, estoque, caixa, produtos ou auditoria **diminuiu**, ou o esquema regrediu | `ops/implantar.ps1` e `ops/retornar-versao.ps1` |
| Divergência de caixa ou de estoque sem explicação depois da virada | Responsável da loja |
| Reenvio de operação da fila que **duplica** venda, baixa ou movimento | Responsável técnico |
| Perda de dados confirmada | Qualquer um; escala para restauração (seção 8, camada banco) |

Não são gatilho de retorno: erro de uma função isolada com contorno (abre-se incidente e corrige-se para frente) e
queda de rede da loja (é o caso da contingência offline, #30).

## 8. Plano de retorno, por camada

**Antes de voltar:** suspender a venda nova nos terminais e fechar os turnos abertos; o roteiro faz o backup do estado
atual. Depois: reconciliar as vendas feitas na janela e registrar o incidente.

| Camada | Como volta | Comprovado em |
|---|---|---|
| API | `.\ops\retornar-versao.ps1` (ou o retorno automático de `implantar.ps1`): sobe a etiqueta anterior sem reconstruir e confere saúde e dados | Ensaio, cenários 2 e 5 |
| Banco | **Não volta.** Migrações aditivas deixam o esquema novo, utilizável pela versão anterior. Só se a anterior **não** rodar sobre o esquema novo: restaurar o backup pré-implantação (`ops/RUNBOOK-RECUPERACAO.md`). Vendas posteriores ao backup precisam ser reconciliadas, por isso é o último recurso | Ensaio, cenário 6 (restaurável e íntegro) |
| Web/PWA | Subir a etiqueta anterior da imagem web; o `sw.js` sem cache faz o navegador trocar a versão | Ensaio, cenário 7 (cabeçalhos); troca de versão no aparelho é manual |
| Desktop | Reinstalar o instalador anterior | **Pendente de ensaio no terminal limpo** |
| Mobile | Republicar a build anterior | **Pendente** (canal de distribuição indefinido) |
| Fila de sincronização nos aparelhos | **Não se apaga.** Fica no aparelho e reenvia por `chaveOperacao`: operação já confirmada responde 200 com o registro original, a pendente responde 201, sem duplicar venda nem baixa | Ensaio, cenários 3 e 5 |

**O que preserva vendas, dados migrados e pendências de sincronização:** (1) o retorno nunca apaga dados nem desfaz
migração; (2) backup criptografado antes de qualquer mudança; (3) toda operação de escrita tem chave de idempotência e o
reenvio devolve o registro original; (4) as contagens são conferidas depois do deploy e depois do retorno.

**Limite conhecido:** vendas feitas **offline** enquanto a API estava fora ficam na fila do aparelho até a reconexão. A
política de contingência (o que o PDV pode concluir sem a API, em especial fiado e cliente identificado) é a #30 e **não
está definida**; este plano só garante que, definida, o reenvio depois do retorno não duplica nada.

## 9. Como ensaiar

```powershell
.\ops\ensaio-virada.ps1                 # sobe o ambiente descartável, executa os 7 cenários e derruba tudo
.\ops\ensaio-virada.ps1 -Manter         # deixa o ambiente no ar para treinar os operadores
.\ops\ensaio-virada.ps1 -Derrubar       # derruba o ambiente mantido
.\ops\verificar-migracoes.ps1           # guarda de migrações contra origin/main
```

Requer Docker e Windows PowerShell 5.1 ou PowerShell 7. O ensaio constrói a API, usa segredos efêmeros e escreve a linha
do resultado em `ops/registro-ensaios-virada.md`. Cenários: 1 versão anterior com dados; 2 migração que falha e retorno
automático; 3 fila reenviada; 4 migração aditiva; 5 retorno manual com esquema avançado; 6 restauração do backup
pré-implantação; 7 Web/PWA publicada.

## 10. Treinamento dos operadores e simulação da virada (registro humano)

**Pendente.** O ensaio automático não treina ninguém: o treinamento acontece no ambiente de ensaio mantido com `-Manter`
(a loja acessa a Web pela URL e pelas credenciais gravadas em `ops/.implantacao/ensaio-credenciais.txt`, fora do Git).
Cada perfil percorre o roteiro do seu papel e o instrutor registra.

| Perfil | Roteiro de treinamento | Instrutor | Data | Participantes | Resultado |
|---|---|---|---|---|---|
| Operador de caixa | Abrir turno, vender (dinheiro e demais meios habilitados), devolver, suprimento, sangria, conciliar e fechar; o que fazer com a rede fora | _pendente_ | _pendente_ | _pendente_ | _pendente_ |
| Estoquista | Receber mercadoria, contar, registrar perda e lote/validade, reposição | _pendente_ | _pendente_ | _pendente_ | _pendente_ |
| Gerente / administrador | Perfis e alçadas, aprovação de ajustes e sangrias, fechamento, relatórios, acionar e comunicar o retorno | _pendente_ | _pendente_ | _pendente_ | _pendente_ |

**Simulação de virada com a equipe** (no ambiente de ensaio, cronometrada): congelar, atualizar com `implantar.ps1`,
verificar, **provocar a falha** (o próprio ensaio faz isso com a migração defeituosa), voltar, reconciliar e liberar.

| Simulação | Responsável | Data | Tempo até liberar / até voltar | Resultado |
|---|---|---|---|---|
| Virada com sucesso | _pendente_ | _pendente_ | _pendente_ | _pendente_ |
| Virada com falha e retorno | _pendente_ | _pendente_ | _pendente_ | _pendente_ |

Os ensaios automatizados executados estão em [ops/registro-ensaios-virada.md](../ops/registro-ensaios-virada.md).

## 11. Pendências e decisões em aberto

| # | Pendência | Impeditiva? | Dono | Situação |
|---|---|---|---|---|
| 1 | Onde hospedar homologação e produção (servidor da loja ou nuvem), domínio e certificado TLS | Sim | operação | aberto |
| 2 | Canal de distribuição do app mobile e da atualização do Desktop (instalador manual, loja de aplicativos ou distribuição interna) | Sim, se esses canais fizerem parte do piloto | operação | aberto |
| 3 | Preencher os responsáveis da seção 5 | Sim | loja e operação | aberto |
| 4 | Treinamento e simulação da seção 10 | Sim (aceite do card) | loja | aberto |
| 5 | Política de contingência offline (#30) | A confirmar | loja | aberto |
| 6 | Ensaiar a reinstalação do Desktop anterior em terminal limpo | Sim, se o Desktop fizer parte do piloto | equipe | aberto |
| 7 | Metas de RPO/RTO e a janela de implantação (hoje: RPO ≤ 24 h, RTO ≤ 4 h, propostas) | A confirmar | operação | aberto |
| 8 | TLS e exposição pública: a imagem web fala HTTP; em produção coloque-a atrás de proxy com HTTPS (decisão da pendência 1) | Sim | operação | aberto |
