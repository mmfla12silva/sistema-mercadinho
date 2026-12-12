package br.com.mercadinho.api.catalogo;

/** Unidades de medida do catálogo. Conversão de embalagem e produto pesável ficam em CAT-02 (#27). */
public enum Unidade {
    UN("Unidade"), KG("Quilograma"), G("Grama"), L("Litro"), ML("Mililitro"), CX("Caixa"), PCT("Pacote");

    private final String descricao;

    Unidade(String descricao) {
        this.descricao = descricao;
    }

    public String descricao() {
        return descricao;
    }

    /** Unidades contadas em peças inteiras; as demais aceitam fração (ex.: 0,350 kg). */
    public boolean inteira() {
        return this == UN || this == CX || this == PCT;
    }
}
