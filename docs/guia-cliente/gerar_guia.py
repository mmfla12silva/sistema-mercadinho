#!/usr/bin/env python3
"""Gera o PDF "Plano de trabalho e guia passo a passo para o cliente" (versão Web/PWA).

Uso (na raiz do repositório):

    python docs/guia-cliente/gerar_guia.py

Entradas: as figuras em `docs/guia-cliente/figuras/` (capturas do sistema de teste com dados fictícios).
Saída: `docs/plano-trabalho-guia-cliente.pdf`.
Requer `reportlab`. A fonte é a Arial do Windows (tem setas e travessão); sem ela, usa a Helvetica.
"""
from __future__ import annotations

import sys
from pathlib import Path

from reportlab.lib import colors
from reportlab.lib.enums import TA_LEFT
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.lib.units import cm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import (BaseDocTemplate, Frame, Image, KeepTogether, NextPageTemplate, PageBreak, PageTemplate,
                                Paragraph, Spacer, Table, TableStyle)

RAIZ = Path(__file__).resolve().parent
FIGURAS = RAIZ / 'figuras'
SAIDA = RAIZ.parent / 'plano-trabalho-guia-cliente.pdf'
DATA = '16/12/2026'
RODAPE = 'Sistema Mercadinho · Plano de trabalho e guia de uso · Rascunho para validação do cliente'

# ---------------------------------------------------------------- fontes e estilos
FONTE, NEGRITO, ITALICO = 'Helvetica', 'Helvetica-Bold', 'Helvetica-Oblique'
for pasta in ('C:/Windows/Fonts', '/usr/share/fonts/truetype/msttcorefonts', '/Library/Fonts'):
    p = Path(pasta)
    if (p / 'arial.ttf').exists() or (p / 'Arial.ttf').exists():
        nome = (lambda n: n if (p / n).exists() else n.capitalize())
        pdfmetrics.registerFont(TTFont('Guia', str(p / nome('arial.ttf'))))
        pdfmetrics.registerFont(TTFont('Guia-B', str(p / nome('arialbd.ttf'))))
        pdfmetrics.registerFont(TTFont('Guia-I', str(p / nome('ariali.ttf'))))
        pdfmetrics.registerFontFamily('Guia', normal='Guia', bold='Guia-B', italic='Guia-I', boldItalic='Guia-B')
        FONTE, NEGRITO, ITALICO = 'Guia', 'Guia-B', 'Guia-I'
        break

VERDE = colors.HexColor('#0b3d38')
DESTAQUE = colors.HexColor('#0e7a6f')
CLARO = colors.HexColor('#e6f3f0')
LINHA = colors.HexColor('#c9d8d5')
ALERTA_FUNDO, ALERTA_BORDA = colors.HexColor('#fdf3e1'), colors.HexColor('#c98a1b')
INFO_FUNDO, INFO_BORDA = colors.HexColor('#eaf2fb'), colors.HexColor('#3b6ea8')
TEXTO = colors.HexColor('#1d2b29')


def estilo(nome, **kw):
    base = dict(fontName=FONTE, fontSize=10, leading=14.2, textColor=TEXTO, alignment=TA_LEFT)
    base.update(kw)
    return ParagraphStyle(nome, **base)


S = {
    'capa_t': estilo('capa_t', fontName=NEGRITO, fontSize=30, leading=34, textColor=VERDE),
    'capa_s': estilo('capa_s', fontSize=15, leading=20, textColor=DESTAQUE),
    'capa_m': estilo('capa_m', fontSize=11, leading=15, textColor=colors.HexColor('#51615e')),
    'h1': estilo('h1', fontName=NEGRITO, fontSize=19, leading=23, textColor=VERDE, spaceBefore=2, spaceAfter=8),
    'h2': estilo('h2', fontName=NEGRITO, fontSize=13, leading=17, textColor=VERDE, spaceBefore=12, spaceAfter=5, keepWithNext=1),
    'h3': estilo('h3', fontName=NEGRITO, fontSize=10.5, leading=14, textColor=DESTAQUE, spaceBefore=6, spaceAfter=2, keepWithNext=1),
    'p': estilo('p', spaceAfter=5),
    'li': estilo('li', leftIndent=14, bulletIndent=3, spaceAfter=2.5),
    'cel': estilo('cel', fontSize=9, leading=12.2),
    'cel_b': estilo('cel_b', fontName=NEGRITO, fontSize=9, leading=12.2, textColor=colors.white),
    'leg': estilo('leg', fontName=ITALICO, fontSize=8.3, leading=10.8, textColor=colors.HexColor('#51615e'), spaceBefore=2),
    'caixa_t': estilo('caixa_t', fontName=NEGRITO, fontSize=9.5, leading=12.5),
    'caixa': estilo('caixa', fontSize=9.3, leading=12.8),
    'passo_n': estilo('passo_n', fontName=NEGRITO, fontSize=9, leading=12, textColor=colors.white, alignment=1),
}

numero_figura = [0]


# ---------------------------------------------------------------- blocos
def P(txt, st='p'):
    return Paragraph(txt, S[st])


def lista(itens):
    return [Paragraph(i, S['li'], bulletText='•') for i in itens]


def passos(itens):
    """Passos numerados: um círculo verde com o número e o texto ao lado."""
    linhas = []
    for n, t in enumerate(itens, 1):
        linhas.append([Paragraph(str(n), S['passo_n']), Paragraph(t, S['cel'].clone('passo', fontSize=10, leading=14.2))])
    tab = Table(linhas, colWidths=[0.6 * cm, 16.2 * cm])
    est = [('VALIGN', (0, 0), (-1, -1), 'TOP'), ('TOPPADDING', (0, 0), (-1, -1), 2.5), ('BOTTOMPADDING', (0, 0), (-1, -1), 2.5),
           ('LEFTPADDING', (1, 0), (1, -1), 7), ('RIGHTPADDING', (0, 0), (0, -1), 0), ('LEFTPADDING', (0, 0), (0, -1), 0)]
    for i in range(len(itens)):
        est.append(('BACKGROUND', (0, i), (0, i), DESTAQUE))
        est.append(('ROUNDEDCORNERS', [4, 4, 4, 4]))
    tab.setStyle(TableStyle(est))
    return tab


def caixa(titulo, texto, tipo='alerta'):
    fundo, borda = (ALERTA_FUNDO, ALERTA_BORDA) if tipo == 'alerta' else (INFO_FUNDO, INFO_BORDA)
    conteudo = [Paragraph(titulo, S['caixa_t']), Paragraph(texto, S['caixa'])]
    t = Table([[conteudo]], colWidths=[17 * cm])
    t.setStyle(TableStyle([('BACKGROUND', (0, 0), (-1, -1), fundo), ('LINEBEFORE', (0, 0), (0, -1), 3, borda),
                           ('LEFTPADDING', (0, 0), (-1, -1), 9), ('RIGHTPADDING', (0, 0), (-1, -1), 9),
                           ('TOPPADDING', (0, 0), (-1, -1), 6), ('BOTTOMPADDING', (0, 0), (-1, -1), 7)]))
    return KeepTogether([Spacer(1, 3), t, Spacer(1, 6)])


def tabela(cabecalho, linhas, larguras):
    dados = [[Paragraph(c, S['cel_b']) for c in cabecalho]]
    for l in linhas:
        dados.append([Paragraph(c, S['cel']) for c in l])
    t = Table(dados, colWidths=[w * cm for w in larguras], repeatRows=1)
    est = [('BACKGROUND', (0, 0), (-1, 0), VERDE), ('VALIGN', (0, 0), (-1, -1), 'TOP'),
           ('GRID', (0, 0), (-1, -1), 0.4, LINHA), ('TOPPADDING', (0, 0), (-1, -1), 4), ('BOTTOMPADDING', (0, 0), (-1, -1), 4),
           ('LEFTPADDING', (0, 0), (-1, -1), 5), ('RIGHTPADDING', (0, 0), (-1, -1), 5)]
    for i in range(1, len(dados)):
        if i % 2 == 0:
            est.append(('BACKGROUND', (0, i), (-1, i), colors.HexColor('#f4f9f8')))
    t.setStyle(TableStyle(est))
    return [t, Spacer(1, 6)]


def _imagem(arquivo, largura_cm, altura_max_cm=None):
    img = Image(str(FIGURAS / f'{arquivo}.jpg'))
    prop = img.imageHeight / img.imageWidth
    w = largura_cm * cm
    if altura_max_cm and w * prop > altura_max_cm * cm:
        w = altura_max_cm * cm / prop
    img.drawWidth, img.drawHeight = w, w * prop
    return img


def figura(arquivo, legenda, largura=12.6, altura_max=None, agrupar=True):
    numero_figura[0] += 1
    img = _imagem(arquivo, largura, altura_max)
    cx = Table([[img], [Paragraph(f'Figura {numero_figura[0]} · {legenda}', S['leg'])]], colWidths=[img.drawWidth])
    cx.setStyle(TableStyle([('BOX', (0, 0), (0, 0), 0.5, LINHA), ('LEFTPADDING', (0, 0), (-1, -1), 0), ('RIGHTPADDING', (0, 0), (-1, -1), 0),
                            ('TOPPADDING', (0, 0), (-1, -1), 0), ('BOTTOMPADDING', (0, 0), (0, 0), 0), ('BOTTOMPADDING', (0, 1), (0, 1), 4)]))
    cx.hAlign = 'LEFT'
    if not agrupar:
        return cx
    return KeepTogether([Spacer(1, 3), cx, Spacer(1, 4)])


def figuras(*itens, largura=8.3):
    """Duas figuras lado a lado (a segunda pode faltar)."""
    celulas = []
    for arquivo, legenda in itens:
        numero_figura[0] += 1
        img = _imagem(arquivo, largura)
        cx = Table([[img], [Paragraph(f'Figura {numero_figura[0]} · {legenda}', S['leg'])]], colWidths=[img.drawWidth])
        cx.setStyle(TableStyle([('BOX', (0, 0), (0, 0), 0.5, LINHA), ('LEFTPADDING', (0, 0), (-1, -1), 0), ('RIGHTPADDING', (0, 0), (-1, -1), 0),
                                ('TOPPADDING', (0, 0), (-1, -1), 0), ('BOTTOMPADDING', (0, 0), (0, 0), 0), ('BOTTOMPADDING', (0, 1), (0, 1), 4)]))
        celulas.append(cx)
    while len(celulas) < 2:
        celulas.append('')
    t = Table([celulas], colWidths=[(largura + 0.4) * cm, (largura + 0.4) * cm])
    t.setStyle(TableStyle([('VALIGN', (0, 0), (-1, -1), 'TOP'), ('LEFTPADDING', (0, 0), (-1, -1), 0), ('RIGHTPADDING', (0, 0), (-1, -1), 0)]))
    t.hAlign = 'LEFT'
    return KeepTogether([Spacer(1, 3), t, Spacer(1, 4)])


# ---------------------------------------------------------------- páginas
def _cabecalho_rodape(c, doc):
    c.saveState()
    c.setFont(FONTE, 7.8)
    c.setFillColor(colors.HexColor('#51615e'))
    c.drawString(2 * cm, 1.2 * cm, RODAPE)
    c.drawRightString(A4[0] - 2 * cm, 1.2 * cm, f'Página {doc.page}')
    c.setStrokeColor(LINHA)
    c.line(2 * cm, 1.6 * cm, A4[0] - 2 * cm, 1.6 * cm)
    c.restoreState()


def _capa(c, doc):
    c.saveState()
    c.setFillColor(VERDE)
    c.rect(0, A4[1] - 1.1 * cm, A4[0], 1.1 * cm, stroke=0, fill=1)
    c.setFillColor(DESTAQUE)
    c.rect(0, A4[1] - 1.3 * cm, A4[0], 0.2 * cm, stroke=0, fill=1)
    c.restoreState()


# ---------------------------------------------------------------- conteúdo
def conteudo():
    h = []

    # ---- capa
    h += [Spacer(1, 3.2 * cm), P('Sistema Mercadinho', 'capa_t'), Spacer(1, 6),
          P('Plano de trabalho e guia passo a passo para o cliente', 'capa_s'), Spacer(1, 10),
          P('Versão Web/PWA (navegador no computador ou no celular)', 'capa_m'),
          P(f'Documento de {DATA} · Rascunho para validação', 'capa_m'), Spacer(1, 1.2 * cm),
          caixa('Leia antes de começar',
                'Este material apresenta o que já funciona para você avaliar e o que ainda falta até o uso real na loja. Ele não é uma entrega '
                'final nem uma autorização de produção. A demonstração usa um sistema de teste com dados fictícios; nenhum dado real da loja '
                'foi usado.', 'info'),
          Spacer(1, 0.4 * cm), P('Neste documento', 'h3')]
    h += lista(['<b>Parte 1:</b> situação atual e plano de trabalho',
                '<b>Parte 2:</b> guia passo a passo de uso do sistema',
                '<b>Parte 3:</b> decisões da loja (padrões aprovados) e como dar retorno'])
    h += [Spacer(1, 0.5 * cm), P('O que mudou desde a versão anterior do guia', 'h3')]
    h += lista(['Telas novas na Web: <b>Clientes</b>, <b>A receber</b>, <b>Conciliação</b>, <b>Ajustes</b> (aprovação de ajuste de estoque), '
                '<b>Compras</b>, <b>A pagar</b> e documentos de compra.',
                'A sessão agora <b>continua ao recarregar a página (F5)</b>.',
                'O fechamento do turno é <b>às cegas</b>: o dinheiro esperado só aparece depois de fechar.',
                'Margem e lucro já aparecem (critério de <b>custo médio</b>).',
                'O vencimento do fiado cai em <b>dia com expediente</b> e o <b>excedente</b> da devolução de fiado é restituído.'])
    h += [NextPageTemplate('corpo'), PageBreak()]

    # ---- Parte 1
    h += [P('Parte 1 · Situação atual e plano de trabalho', 'h1'), P('1.1 O que já foi verificado', 'h2'),
          P('Os percursos abaixo foram executados com o sistema completo no ar (tela, API e banco de dados) e com dados fictícios.')]
    h += tabela(['Área', 'O que foi percorrido', 'Resultado'], [
        ['Acesso', 'Entrar com usuário administrador; recarregar a página (F5); sair', 'Funciona; a sessão fica só na aba'],
        ['Produtos', 'Cadastrar produto com preço e código de barras', 'Funciona'],
        ['Clientes', 'Cadastrar cliente; ver situação do fiado, histórico e títulos; inativar', 'Funciona (tela e API)'],
        ['Caixa', 'Abrir turno com fundo inicial; fechar com contagem às cegas', 'Funciona; diferença exige justificativa'],
        ['PDV', 'Venda por leitor de código de barras, em dinheiro, com troco', 'Funciona'],
        ['Fiado', 'Venda a prazo, bloqueio por saldo aberto, baixa parcial, quitação e estorno (tela A receber)', 'Funciona (tela e API)'],
        ['Devolução', 'Devolução com motivo e destino; recusa de devolução em duplicidade', 'Funciona'],
        ['Estoque', 'Contagem com divergência; aprovação ou rejeição na tela Ajustes', 'Funciona; quem pediu não aprova o próprio ajuste'],
        ['Compras', 'Fornecedores, pedidos, entrega e documentos de compra com conferência', 'Telas disponíveis, percorridas com a API real'],
        ['A pagar', 'Lançar despesa em parcelas; pagar parcela; estornar pagamento', 'Telas disponíveis, percorridas com a API real'],
        ['Conciliação', 'Importar extrato de cartão/Pix, ver pendências e resolvê-las', 'Tela disponível; sem maquininha real'],
        ['Financeiro e Painel', 'Resultado por competência com custo médio e fluxo de caixa; painel gerencial', 'Funciona; veja a observação abaixo'],
        ['Sem rede', 'Queda real da API na contagem: busca no catálogo salvo, fila local e envio ao voltar', 'Funciona só na contagem'],
        ['Celular', 'PDV, cabeçalho e menu inferior em telas de 360 a 375 px', 'Ajustado e conferido'],
    ], [3.0, 9.0, 5.0])
    h += [P('1.2 O que ainda não foi validado', 'h2')]
    h += tabela(['Item', 'Situação'], [
        ['Aplicativo Mobile (estoque)', 'Não avaliado nesta demonstração'],
        ['Aplicativo Desktop com leitor, impressora, balança e gaveta', 'Não testado com os equipamentos reais da loja'],
        ['Maquininha de cartão e Pix', 'Não integrado; no teste só dinheiro foi exercitado'],
        ['Emissão fiscal', 'Depende da homologação do cenário fiscal da loja'],
        ['Venda sem rede (contingência) e fechamento com pendências', 'Ainda não repetido com queda real'],
        ['Conferência “compras recebidas × obrigações a pagar” no Painel',
         'Na demonstração, o Painel apontou diferença quando a obrigação veio de um documento de compra. A equipe vai analisar antes do piloto; '
         'as demais conferências fecharam.'],
        ['Piloto assistido na loja', 'Ainda não realizado'],
    ], [7.0, 10.0])

    h += [P('1.3 Plano de trabalho por fases', 'h2'),
          P('As fases seguem uma ordem lógica. Os prazos ainda não estão fixados: dependem da disponibilidade dos equipamentos e da conclusão de cada '
            'fase anterior. Combinamos as datas com você depois da fase 1.')]
    h += tabela(['Fase', 'Entregas', 'Depende de', 'Situação'], [
        ['1. Validação do cliente', 'Você usa o sistema com este guia e anota dúvidas, faltas e o que não combina com a rotina', 'Acesso ao ambiente de teste',
         '<b>Em andamento</b>'],
        ['2. Decisões da loja', 'Padrão recomendado para cada decisão em aberto (Parte 3)', 'Fase 1 (ajuda a decidir)', '<b>Padrões aprovados</b>; a loja pode pedir mudança'],
        ['3. Telas que faltam na Web', 'Clientes, A receber, Conciliação, Ajustes, Compras, A pagar e documentos de compra', 'Decisões da fase 2',
         '<b>Concluída</b> na Web'],
        ['4. Equipamentos e pagamentos', 'Teste com leitor, impressora, balança e gaveta; maquininha e Pix; cenário fiscal; aplicativos Mobile e Desktop',
         'Equipamentos e contratos da loja', 'A fazer'],
        ['5. Operação sem rede', 'Venda em contingência e fechamento de turno com pendências, com queda real', 'Política de contingência definida', 'A fazer'],
        ['6. Preparação da loja', 'Carga inicial de produtos e saldos; usuários e perfis; backup e restauração verificados; implantação',
         'Cadastros e saldos da loja', 'A fazer'],
        ['7. Piloto assistido', 'Uso real na loja, com acompanhamento, por um período combinado', 'Fases 4 a 6', 'A fazer'],
    ], [3.4, 7.2, 3.6, 2.8])
    h += [P('Como acompanhamos', 'h3'),
          P('Cada fase é entregue com a lista do que foi testado, o resultado e o que ficou pendente. Só passamos à fase seguinte depois que você confirmar.'),
          PageBreak()]

    # ---- Parte 2
    h += [P('Parte 2 · Guia passo a passo de uso', 'h1'),
          P('Siga a ordem abaixo na primeira vez. Cada passo diz o que fazer e o que você deve ver na tela.'),
          P('2.1 Antes de começar', 'h2')]
    h += lista(['Abra o endereço do sistema de teste que enviamos, no navegador do computador ou do celular.',
                'Use o e-mail e a senha de teste enviados separadamente. Não compartilhe a senha nem a anote em local visível.',
                'No topo da tela aparece o nome da loja e do operador. O menu lateral (no celular, o menu inferior) mostra as áreas: PDV, Devolução, '
                'Contingência, Contagem, Produtos, Clientes, Acesso, Compras, A pagar, A receber, Ajustes, Conciliação, Financeiro, Painel e '
                'Aparência. O que aparece depende das permissões do seu perfil.',
                'Na parte de baixo da tela há sempre o status de conexão (“Conectado” ou “Sem conexão”) e o de sincronização.'])

    h += [P('2.2 Entrar no sistema', 'h2'),
          passos(['Na tela “Entrar”, digite o e-mail e a senha.', 'Clique em <b>Entrar</b> (ou aperte Enter).',
                  'Você deve ver o nome da loja no topo e, se não houver caixa aberto, a tela <b>Abrir caixa</b>.']),
          figura('01_entrar', 'Tela de entrada.', 7.6),
          caixa('Sessão ao recarregar a página',
                'Se você apertar F5, o sistema <b>continua com a sua sessão</b>. Ela fica guardada só nesta aba do navegador: ao fechar a aba, '
                'clicar em <b>Sair</b> ou quando a sessão vencer ou for revogada, o sistema pede o login de novo.')]

    h += [P('2.3 Cadastrar um produto', 'h2'),
          passos(['No menu, abra <b>Produtos</b>.',
                  'Clique em <b>Novo produto</b> e preencha SKU, Descrição, Unidade, Preço (R$) e Códigos de barras (mais de um, separe por vírgula ou '
                  'espaço). Marque “Produto pesável” só se ele for vendido por peso.',
                  'Clique em <b>Cadastrar produto</b>. O produto aparece na lista e já pode ser vendido no PDV.',
                  'Depois de salvo, o produto pode ser consultado e alterado na própria lista.']),
          figuras(('02_produtos', 'Lista de produtos.'), ('03_produto_novo', 'Cadastro de produto.'))]

    h += [P('2.4 Cadastrar e consultar clientes', 'h2'),
          P('O cadastro é obrigatório para vender a prazo (fiado). A tela <b>Clientes</b> também mostra, por cliente, a situação do fiado.'),
          passos(['No menu, abra <b>Clientes</b>. Para achar alguém, digite nome, CPF/CNPJ ou telefone em <b>Buscar</b>. “Mostrar inativos” inclui '
                  'os cadastros desativados.',
                  'Clique em <b>Novo cliente</b> e preencha Nome e CPF ou CNPJ (telefone e e-mail são opcionais). Clique em <b>Cadastrar cliente</b>.',
                  'Clique no cartão de um cliente para ver <b>Fiado</b> (se está bloqueado, o saldo em aberto e o próximo vencimento), '
                  '<b>Dados</b> (que podem ser corrigidos) e <b>Histórico</b> (vendas e títulos de fiado).',
                  '<b>Inativar cliente</b> não é permitido enquanto houver fiado em aberto.']),
          figuras(('16_cliente_novo', 'Novo cliente.'), ('18_clientes', 'Lista de clientes.')),
          figura('18b_cliente_detalhe', 'Cliente com fiado em aberto: bloqueado para novas vendas até a quitação integral.', 10.6)]

    h += [P('2.5 Abrir o caixa', 'h2'),
          passos(['Na tela <b>Abrir caixa</b>, confira o Terminal (por padrão, CAIXA-01).',
                  'Informe o <b>Fundo inicial</b> em reais (o dinheiro que está na gaveta ao começar). Pode ser 0,00.',
                  'Clique em <b>Abrir turno</b>. O PDV é aberto e o turno fica registrado em seu nome.']),
          figura('04_abrir_caixa', 'Abrir caixa. O menu lateral mostra todas as áreas; embaixo, o status de conexão e de sincronização.', 11)]

    h += [P('2.6 Fazer uma venda no PDV', 'h2'),
          passos(['Com o cursor no campo de busca, leia o código de barras com o leitor ou digite o código e aperte Enter. O item entra no carrinho.',
                  'Para várias unidades, digite <b>quantidade*código</b>. Exemplo: 2*7891000300305 adiciona duas unidades.',
                  'Para ajustar um item, escolha a linha com as setas ↑ e ↓ e use <b>F4</b> para alterar a quantidade, ou <b>Delete</b> para remover o '
                  'item. <b>F8</b> limpa o carrinho (o sistema pede confirmação).',
                  'O total fica sempre visível. Quando terminar de lançar, aperte <b>F2</b> (Pagamento).',
                  'Escolha a forma de pagamento pelo número: 1 Dinheiro, 2 Cartão de débito, 3 Cartão de crédito, 4 Pix, 5 Fiado (a prazo).',
                  'Em dinheiro, digite o <b>Valor recebido</b> (R$). O sistema mostra o Troco. Clique em <b>Concluir venda</b> (Enter).',
                  'A tela mostra “Venda N registrada”, o total, o valor pago e o troco. Aperte Enter para começar uma nova venda.']),
          figuras(('05_pdv_carrinho', 'PDV com 2 × Arroz e 1 × Feijão. Total e botão Pagamento (F2) sempre visíveis.'),
                  ('06_pagamento', 'Forma de pagamento: teclas 1 a 5. O fiado só é liberado com cliente identificado.')),
          figuras(('07_dinheiro_troco', 'Dinheiro: valor recebido R$ 100,00 e troco calculado.'),
                  ('08_venda_registrada', 'Venda registrada: total, valor pago e troco.')),
          caixa('Neste teste',
                'Só o pagamento em dinheiro e o fiado foram exercitados. Cartão e Pix aparecem como opções, mas a integração com a maquininha ainda não '
                'foi validada. Identificar o cliente nas vendas que não são fiado é <b>opcional</b> (serve só de registro).', 'info'),
          P('Teclas do PDV', 'h3')]
    h += tabela(['Tecla', 'Função no PDV'], [
        ['Enter', 'Busca e adiciona o item; depois da venda, inicia uma nova'], ['↑ / ↓', 'Escolhem a linha do carrinho'],
        ['F4', 'Altera a quantidade do item escolhido'], ['Delete', 'Remove o item escolhido'], ['F8', 'Limpa o carrinho (com confirmação)'],
        ['F2', 'Abre o pagamento'], ['1 a 5', 'Escolhem a forma de pagamento'],
        ['F9', 'Reimprime o último comprovante (impressora no aplicativo Desktop)'],
        ['F6', 'Lê o peso da balança, quando houver balança (aplicativo Desktop)'], ['F10', 'Fecha o turno'], ['Esc', 'Volta ou cancela a janela aberta'],
    ], [3.0, 14.0])

    h += [P('2.7 Vender a prazo (fiado)', 'h2'),
          passos(['Na janela de pagamento, abra <b>Identificar cliente</b>, digite nome, CPF/CNPJ ou telefone e tecle Enter. A busca exige conexão. '
                  'Clique no nome do cliente.',
                  'O sistema consulta o saldo do cliente e mostra “Sem fiado em aberto”. Se ele tem fiado em aberto, a venda fica bloqueada até a '
                  'quitação integral.',
                  'Sem saldo em aberto, a opção <b>5 · Fiado (a prazo)</b> é liberada. Escolha-a e confirme; depois escolha o prazo de 15 ou 30 dias.',
                  'Clique em <b>Concluir venda</b> (Enter). O valor total fica a prazo e não entra no caixa na hora. O comprovante mostra “Pago R$ 0,00” e '
                  '“A prazo (fiado)” com o valor.']),
          figuras(('09_pdv_buscar_cliente', 'Busca do cliente na janela de pagamento (dados fictícios).'),
                  ('10_pdv_fiado_cliente', 'Cliente identificado, sem fiado em aberto, e opção 5 escolhida.')),
          figuras(('11_pdv_prazo', 'Prazo do fiado: 15 ou 30 dias. Nada entra no caixa agora.'),
                  ('12_fiado_comprovante', 'Comprovante da venda a prazo: pago R$ 0,00 e valor a prazo.')),
          caixa('Regras do fiado',
                'Recebimento parcial mantém o bloqueio. A quitação integral libera o cliente. Se o recebimento for estornado e o saldo reabrir, o bloqueio volta. '
                'O prazo conta em <b>dias corridos</b> a partir da venda; se o vencimento cair em <b>domingo ou feriado nacional</b>, passa para o próximo dia '
                'com expediente. Feriados municipais e dias de folga da loja não entram nesse cálculo.', 'info')]

    h += [P('2.8 Registrar uma devolução', 'h2'),
          passos(['No menu, abra <b>Devolução</b>.',
                  'Informe o <b>Número da venda</b> ou clique na venda, na lista, para abrir a venda original.',
                  'Em cada item, preencha <b>Devolver</b> com a quantidade e escolha o <b>Destino</b>: “Volta ao estoque para revenda” ou “Descarte '
                  '(avaria ou validade)”. O sistema mostra o valor devolvido.',
                  'Preencha o <b>Motivo</b> e, em “Restituição por meio de pagamento”, o valor devolvido em cada meio (por exemplo, dinheiro).',
                  'Clique em <b>Registrar devolução</b>. A tela confirma com a mensagem “Devolução N registrada” e o valor restituído.',
                  'Em dinheiro, o valor sai do caixa do turno. Devolver de novo o que já foi devolvido é recusado.',
                  'Na venda a prazo, a devolução abate primeiro o saldo em aberto. Se o valor passar do saldo, o <b>excedente é restituído</b> ao cliente.']),
          figuras(('13_devolucao_lista', 'Devolução: escolha a venda pela lista ou digitando o número.'),
                  ('14_devolucao_preenchida', 'Devolução preenchida: quantidade, destino, motivo e restituição em dinheiro.'))]

    h += [P('2.9 Fechar o turno (contagem às cegas)', 'h2'),
          passos(['No PDV, aperte <b>F10</b> (ou use o botão Fechar turno).',
                  'Conte o dinheiro da gaveta e informe o <b>Valor contado no caixa</b> (R$). O campo vem <b>vazio</b> e o dinheiro esperado fica '
                  '<b>oculto</b> até o fechamento: a contagem é às cegas.',
                  'Se houver diferença, o sistema exige a <b>Justificativa da diferença</b>. Preencha e clique em <b>Fechar turno</b>.',
                  'Aparece “Turno fechado” com o <b>esperado</b>, o <b>contado</b> e a <b>diferença</b>. O caixa só pode ser aberto de novo por uma nova '
                  'abertura de turno.']),
          figuras(('15_fechar_turno', 'Fechar turno: campo vazio e valor esperado oculto.'),
                  ('16_fechar_turno_justificativa', 'Valor contado diferente do esperado: o sistema exige justificativa.')),
          figura('17_turno_fechado', 'Turno fechado: esperado R$ 228,00 (fundo 100,00 + vendas 77,00 + recebimentos 60,00 − devolução 9,00), contado R$ 225,00.', 8.4),
          caixa('Sangria e saldo',
                'A sangria (retirada de dinheiro) até <b>R$ 200,00</b> não precisa de autorização; acima disso exige. A loja pode ajustar esse valor. '
                'O sistema <b>permite saldo de estoque negativo</b>: a venda não é travada, e a diferença é tratada na contagem e no ajuste.', 'info')]

    h += [P('2.10 Receber o fiado (A receber)', 'h2'),
          P('A tela <b>A receber</b> reúne os títulos de fiado e os de cartão e Pix, com as faixas de atraso.'),
          passos(['No menu, abra <b>A receber</b>. Filtre por Situação (em aberto, quitadas, todas) e por Origem (fiado, cartão, Pix).',
                  'Clique no título para ver as parcelas e os recebimentos já feitos.',
                  'Em <b>Receber parcela</b>, escolha o meio de recebimento, informe o <b>Valor recebido</b> e clique em <b>Registrar recebimento</b>. '
                  'Em dinheiro, o valor entra no caixa do seu turno aberto: abra o caixa antes.',
                  'Recebimento parcial mantém o bloqueio do cliente; a quitação integral libera. Cada recebimento tem <b>Comprovante</b> e, se foi '
                  'engano, <b>Estornar</b> (o motivo é obrigatório e o bloqueio volta se o saldo reabrir).']),
          figuras(('19_a_receber', 'A receber: faixas de atraso e títulos.'), ('20_receber_parcela', 'Receber parcela: meio, valor e observação.')),
          figura('20b_receber_detalhe', 'Título com dois recebimentos, comprovante e estorno.', 8.4)]

    h += [P('2.11 Contar o estoque e aprovar ajustes', 'h2'),
          passos(['No menu, abra <b>Contagem</b>. Busque o produto por código de barras, SKU ou nome e clique em <b>Buscar</b>.',
                  'Informe a <b>Quantidade contada</b> e, se quiser, o Motivo. Clique em <b>Registrar contagem</b>.',
                  'O sistema calcula a divergência entre o contado e o saldo e a deixa aguardando aprovação. O saldo só muda depois da aprovação.',
                  'Em <b>Ajustes</b>, quem tem permissão vê os ajustes pendentes e clica em <b>Aprovar</b> ou <b>Rejeitar</b>. Depois de aprovado, '
                  'o saldo passa a ser a quantidade contada.']),
          figuras(('24_contagem', 'Contagem: produto, quantidade e motivo.'), ('24b_contagem_enviada', 'Fila de contagens: divergência calculada.')),
          figura('25_ajustes', 'Ajustes de estoque: variação, saldo no registro e saldo atual, com Aprovar e Rejeitar.', 8.4),
          caixa('Quem pediu não aprova',
                'Quem pediu o ajuste <b>não pode aprová-lo</b>: outra pessoa precisa fazer isso (a tela avisa e deixa só “Rejeitar”). A exceção é quem '
                'tem alçada superior, como o dono; nesse caso a aprovação fica registrada como autoaprovação.', 'info')]

    h += [P('2.12 Compras', 'h2'),
          P('A tela <b>Compras</b> tem três abas: <b>Pedidos</b>, <b>Documentos</b> e <b>Fornecedores</b>.'),
          passos(['Em <b>Fornecedores</b>, use <b>Novo fornecedor</b> para cadastrar quem vende para a loja.',
                  'Em <b>Pedidos</b>, clique em <b>Novo pedido</b>, escolha o fornecedor, adicione os produtos com quantidade e custo e salve como '
                  'rascunho. Quem tem permissão aprova o pedido.',
                  'Quando a mercadoria chega, use <b>Receber entrega</b> e informe a quantidade recebida de cada item. É possível receber em partes e '
                  'cancelar o saldo ou o pedido, com motivo.',
                  'Em <b>Documentos</b>, registre a nota do fornecedor. A <b>conferência</b> compara o documento com o que foi entregue e com o total: '
                  'cada divergência exige justificativa. Conferido o documento, a obrigação é gerada em <b>A pagar</b>.',
                  'Mercadoria com defeito volta pelo <b>Devolver ao fornecedor</b>, no documento.']),
          figuras(('22_compras_pedidos', 'Compras · Pedidos.'), ('23_compras_documentos', 'Compras · Documentos.')),
          figura('23b_documento_detalhe', 'Documento conferido: itens, divergências justificadas e devolução ao fornecedor.', 8.4)]

    h += [P('2.13 Contas a pagar', 'h2'),
          passos(['No menu, abra <b>A pagar</b>. Filtre por Situação e por Origem (compra ou despesa).',
                  'Para uma despesa (energia, aluguel), clique em <b>Nova despesa</b>: informe a descrição, a categoria, o valor total, o número de '
                  'parcelas (de 1 a 24) e o primeiro vencimento, e clique em <b>Lançar despesa</b>.',
                  'Clique na conta para ver as parcelas. Em <b>Pagar parcela</b>, informe o meio e o valor e confirme. A data do pagamento não pode ser futura.',
                  'Pagamento lançado por engano: use <b>Estornar</b>, com o motivo.']),
          figuras(('21_a_pagar', 'Contas a pagar.'), ('21b_a_pagar_detalhe', 'Despesa com a parcela e o botão Pagar parcela.'))]

    h += [P('2.14 Conciliação de cartão e Pix', 'h2'),
          P('Compara o que o PDV registrou com o extrato do adquirente ou do banco, para achar diferenças.'),
          passos(['No menu, abra <b>Conciliação</b> e escolha o período.',
                  'Clique em <b>Importar extrato</b>, informe o adquirente ou PSP e escolha o arquivo CSV (ou cole o conteúdo). Importar o mesmo extrato '
                  'duas vezes não duplica nada.',
                  'Veja os totais por situação (conciliadas, pendentes e resolvidas) e os pagamentos do PDV sem retorno no extrato.',
                  'Em cada pendência, escolha a decisão (por exemplo, aceitar a divergência ou marcar como estornada fora do sistema), escreva o motivo e '
                  '<b>Confirme a decisão</b>.']),
          figura('26_conciliacao', 'Conciliação de cartão e Pix, sem transações no período da demonstração.', 8.4),
          caixa('Neste teste', 'A tela foi verificada com a API, mas não há maquininha nem extrato reais: a validação com os dados da loja fica para a fase 4.', 'info')]

    h += [P('2.15 Consultar Financeiro e Painel', 'h2'),
          passos(['Abra <b>Financeiro</b> para ver o resultado por competência (vendas, devoluções, receita líquida, custo da mercadoria, lucro bruto e '
                  'despesas), o fluxo realizado de caixa e as despesas por categoria.',
                  'Abra <b>Painel</b> para ver vendas líquidas, número de vendas, tíquete médio, dinheiro esperado e fiado a receber.',
                  'Os dois usam as mesmas fontes. Se uma conferência automática entre elas não fechar, o Painel mostra um aviso com a diferença.',
                  'O custo da mercadoria usa o <b>custo médio</b>. Vendas sem custo conhecido (produto sem entrada anterior) deixam a margem incompleta e '
                  'aparecem como aviso.']),
          figuras(('27_financeiro', 'Financeiro: resultado por competência.'), ('27b_financeiro_resultado', 'Fluxo realizado de caixa e despesas por categoria.')),
          figura('28_painel', 'Painel gerencial: vendas líquidas e número de vendas.', 8.4)]

    h += [P('2.16 Quando a internet cair', 'h2'),
          passos(['A barra de baixo muda para <b>Sem conexão (modo offline)</b> em poucos segundos, e aparece um aviso no topo.',
                  'O catálogo salvo no aparelho continua disponível para buscar produtos.',
                  'Na Contagem, a contagem é guardada no aparelho e fica como “Pendente de envio”. O menu mostra o número de pendências.',
                  'Venda, pagamento em cartão ou Pix, caixa e fiscal exigem conexão. Venda a prazo e venda com cliente identificado também: o saldo '
                  'precisa ser confirmado pelo servidor.',
                  'Quando a conexão voltar (até cerca de 20 segundos), o sistema envia sozinho o que estava pendente, uma única vez, e a barra mostra '
                  '“Tudo sincronizado”.']),
          figura('29_offline', 'Sem conexão: aviso no topo, “Sem conexão (modo offline)” embaixo e a contagem guardada no aparelho (menu com “(1)”).', 11),
          caixa('Importante',
                'Não limpe os dados do navegador enquanto houver pendências, para não perder o que ainda não foi enviado. A venda feita totalmente sem rede '
                '(Contingência) ainda não foi repetida com queda real e será validada na fase 5.')]

    h += [P('2.17 Usar no celular', 'h2')]
    texto = lista(['Abra o mesmo endereço no navegador do celular. A tela se ajusta para telas de 360 a 375 px, sem rolagem para os lados.',
                   'O menu inferior rola para os lados quando há mais áreas do que cabem na tela.',
                   'O cabeçalho mostra o nome da loja e do operador de forma compacta.'])
    lado = Table([[texto, figura('30_celular', 'PDV no celular, com o menu inferior.', 4.2, 8.6, agrupar=False)]], colWidths=[11.6 * cm, 5.4 * cm])
    lado.setStyle(TableStyle([('VALIGN', (0, 0), (-1, -1), 'TOP'), ('LEFTPADDING', (0, 0), (-1, -1), 0), ('RIGHTPADDING', (0, 0), (-1, -1), 0)]))
    h += [lado]

    h += [P('2.18 Aparência e acesso', 'h2')]
    h += lista(['<b>Aparência</b> permite ajustar o tema da loja, com prévia antes de salvar. A última configuração válida fica guardada.',
                '<b>Acesso</b> reúne usuários e perfis. Quem não tem permissão para uma área não a vê, e a API também recusa a operação.'])

    h += [P('2.19 Problemas comuns', 'h2')]
    h += tabela(['O que aconteceu', 'O que fazer'], [
        ['Busca mostra “API respondeu 500” logo após a queda', 'Aguarde até 20 segundos: o sistema passa para o modo offline e a busca usa o catálogo salvo.'],
        ['Voltou para a tela de entrada', 'A sessão venceu ou você fechou a aba ou clicou em Sair. Entre de novo. Recarregar (F5) não encerra a sessão.'],
        ['“Sem conexão” no topo', 'Verifique a internet. Contagens ficam guardadas e seguem sozinhas quando voltar.'],
        ['Cliente não pode comprar a prazo', 'Ele tem fiado em aberto. A venda só é liberada com a quitação integral (veja A receber).'],
        ['Fiado indisponível na janela de pagamento', 'Identifique um cliente cadastrado, sem saldo em aberto, e confirme que há conexão.'],
        ['Fechamento pede justificativa', 'O valor contado difere do esperado. Escreva o motivo da diferença.'],
        ['Não consigo receber em dinheiro em A receber', 'O dinheiro entra no caixa do seu turno: abra o caixa primeiro.'],
        ['Não consigo aprovar um ajuste de estoque', 'Quem pediu não aprova o próprio ajuste. Peça a outra pessoa com permissão.'],
        ['Não consigo abrir uma área do menu', 'Seu perfil não tem a permissão. Peça ao administrador da loja.'],
        ['Devolução recusada', 'Item já devolvido ou venda cancelada.'],
        ['Produto não encontrado na busca', 'Confira o código de barras ou o SKU no cadastro de Produtos.'],
    ], [6.0, 11.0])
    h += [PageBreak()]

    # ---- Parte 3
    h += [P('Parte 3 · Decisões da loja e retorno', 'h1'), P('3.1 Decisões: o padrão recomendado já está valendo', 'h2'),
          P('Para cada decisão em aberto, o cliente aprovou seguir a <b>recomendação padrão</b>. Ela vale daqui para a frente e pode ser mudada a '
            'pedido da loja; o que já foi registrado não é alterado.')]
    h += tabela(['#', 'Decisão', 'Padrão adotado'], [
        ['1', 'Sessão ao recarregar a página', 'Mantém a sessão na aba: F5 não pede o login. Fechar a aba ou Sair encerra.'],
        ['2', 'Contagem do dinheiro no fechamento', 'Contagem às cegas: campo vazio e esperado oculto até o fechamento.'],
        ['3', 'Critério de custo da mercadoria', 'Custo médio. Margem e lucro aparecem no Financeiro e no Painel.'],
        ['4', 'Quando identificar o cliente nas vendas que não são fiado', 'Opcional (só registro). No fiado, é obrigatório.'],
        ['5', 'Vencimento do fiado e dias sem expediente', 'Dias corridos a partir da venda (15 ou 30). Domingo e feriado nacional passam ao próximo dia com expediente.'],
        ['6', 'Excedente na devolução de fiado parcialmente pago', 'A devolução abate o saldo em aberto; o excedente é restituído ao cliente.'],
        ['7', 'Aprovação do próprio ajuste de estoque', 'Quem pediu não aprova, salvo alçada superior (fica auditado).'],
        ['8', 'Limite de sangria sem autorização', 'R$ 200,00; acima disso exige autorização. A loja ajusta o valor.'],
        ['9', 'Saldo de estoque negativo', 'Permitido; a divergência vai para a contagem e o ajuste.'],
    ], [0.8, 6.2, 10.0])
    h += [P('3.2 O que ainda depende da loja', 'h2')]
    h += lista(['Confirmar, durante o piloto, se os padrões acima combinam com a rotina do balcão.',
                'Informar <b>feriados municipais e dias sem expediente da loja</b>, se quiser que entrem no cálculo do vencimento do fiado.',
                'Definir a política de <b>contingência</b> (venda e fechamento sem rede) antes da fase 5.',
                'Informar os equipamentos e contratos (leitor, impressora, balança, gaveta, maquininha e cenário fiscal) para a fase 4.',
                'Passar a lista do que mais incomoda no PDV (ajustes de aparência e de uso), quando houver.'])
    h += [P('3.3 Como dar retorno', 'h2')]
    h += lista(['Anote, durante o uso, o que foi difícil de entender, o que faltou e o que não combina com a rotina da loja.',
                'Se possível, envie prints da tela e descreva o que você estava tentando fazer.',
                'Informe o horário aproximado, a área do menu e se estava no computador ou no celular.',
                'Não envie senhas nem dados pessoais de clientes reais nos prints.'])
    h += [caixa('Próximo passo', 'Depois do seu retorno, consolidamos a lista de ajustes, registramos as decisões da loja e combinamos os prazos das fases 4 a 7.', 'info'),
          Spacer(1, 8), P('<i>Dados de teste são fictícios. Nenhum dado real da loja foi usado nesta demonstração.</i>')]
    return h


def main(saida: Path = SAIDA) -> None:
    doc = BaseDocTemplate(str(saida), pagesize=A4, leftMargin=2 * cm, rightMargin=2 * cm, topMargin=1.8 * cm, bottomMargin=2.1 * cm,
                          title='Sistema Mercadinho · Plano de trabalho e guia do cliente', author='Sistema Mercadinho',
                          subject='Guia passo a passo da versão Web/PWA (rascunho para validação)')
    quadro = Frame(doc.leftMargin, doc.bottomMargin, doc.width, doc.height, id='f', leftPadding=0, rightPadding=0, topPadding=0, bottomPadding=0)
    doc.addPageTemplates([PageTemplate(id='capa', frames=[quadro], onPage=_capa),
                          PageTemplate(id='corpo', frames=[quadro], onPage=_cabecalho_rodape)])
    doc.build(conteudo())
    print(f'PDF gerado: {saida} ({numero_figura[0]} figuras)')


if __name__ == '__main__':
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else SAIDA)
