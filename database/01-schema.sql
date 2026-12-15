CREATE TABLE produtos (
 id BIGINT PRIMARY KEY,
 nome VARCHAR(160) NOT NULL,
 descricao TEXT NOT NULL,
 categoria VARCHAR(70) NOT NULL,
 preco NUMERIC(12,2) NOT NULL CHECK (preco > 0),
 estoque INTEGER NOT NULL CHECK (estoque >= 0)
);
CREATE TABLE pedidos (
 id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 usuario_id VARCHAR(80) NOT NULL,
 carrinho_revisao UUID NOT NULL,
 criado_em TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 total NUMERIC(18,2) NOT NULL CHECK (total > 0),
 CONSTRAINT pedido_idempotente UNIQUE (usuario_id, carrinho_revisao)
);

CREATE TABLE itens_pedido (
 pedido_id BIGINT NOT NULL REFERENCES pedidos(id),
 produto_id BIGINT NOT NULL REFERENCES produtos(id),
 quantidade INTEGER NOT NULL CHECK (quantidade > 0),
 preco_unitario NUMERIC(12,2) NOT NULL CHECK (preco_unitario > 0),
 PRIMARY KEY (pedido_id, produto_id)
);
