package br.edu.senai.ecommerce;

import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CheckoutService {
    private final CartService carts;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final boolean demoEnabled;

    public record OrderItem(long produtoId, int quantidade, BigDecimal precoUnitario) {}
    public record Order(long pedidoId, String usuarioId, UUID revisao,
                        BigDecimal total, List<OrderItem> itens, boolean repetido) {}

                        
    public CheckoutService(CartService carts, JdbcTemplate jdbc, TransactionTemplate tx,
                           @Value("${app.demo-failure-enabled}") boolean demoEnabled) {
        this.carts = carts;
        this.jdbc = jdbc;
        this.tx = tx;
        this.demoEnabled = demoEnabled;
    }

    public Order checkout(String user, UUID revision, boolean simulate) {
        CartService.key(user);
        if (revision == null) throw bad("Informe a revisão retornada pelo carrinho");
        if (simulate && !demoEnabled) throw bad("Simulação desabilitada");
        // Lê o hash no Redis antes de começar a transação relacional.
        CartService.Cart snapshot = carts.get(user);
        Order order = Objects.requireNonNull(tx.execute(status -> {
            // Serializa checkouts de um mesmo usuário, inclusive em múltiplas instâncias.
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", user);
            Order previous = find(user, revision);
            if (previous != null) return previous;

            if (!revision.toString().equals(snapshot.revisao()) || snapshot.itens().isEmpty())
                throw conflict("Carrinho vazio, expirado ou revisão desatualizada");
            // CAS: impede edição durante o checkout e detecta mutações após o snapshot.
            if (!carts.freeze(user, revision))
                throw conflict("A revisão do carrinho mudou; consulte novamente");

            List<OrderItem> items = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO;
            try {
                // Ordem global de ids reduz deadlocks quando carrinhos se sobrepõem.
                for (var item : new TreeMap<>(snapshot.itens()).entrySet()) {
                    var rows = jdbc.queryForList("SELECT preco, estoque FROM produtos WHERE id = ? FOR UPDATE", item.getKey());
                    if (rows.isEmpty()) throw conflict("Produto inexistente: " + item.getKey());
                    var row = rows.get(0);
                    if (((Number) row.get("estoque")).intValue() < item.getValue())
                        throw conflict("Estoque insuficiente para o produto " + item.getKey());
                    BigDecimal price = (BigDecimal) row.get("preco");
                    items.add(new OrderItem(item.getKey(), item.getValue(), price));
                    total = total.add(price.multiply(BigDecimal.valueOf(item.getValue())));
                }
            } catch (ResponseStatusException expected) {
                // Ainda não houve escrita relacional. Libera a revisão enquanto o lock
                // de usuário continua ativo; a exceção provoca ROLLBACK.
                carts.unfreeze(user, revision);
                throw expected;
            }

            Long id = jdbc.queryForObject("""
                INSERT INTO pedidos(usuario_id, carrinho_revisao, total)
                VALUES (?, ?, ?) RETURNING id
                """, Long.class, user, revision, total);
            if (id == null) throw new IllegalStateException("Pedido não retornado");
            for (OrderItem item : items) {
                jdbc.update("INSERT INTO itens_pedido(pedido_id, produto_id, quantidade, preco_unitario) VALUES(?,?,?,?)",
                    id, item.produtoId(), item.quantidade(), item.precoUnitario());
                int updated = jdbc.update("UPDATE produtos SET estoque = estoque - ? WHERE id = ? AND estoque >= ?",
                    item.quantidade(), item.produtoId(), item.quantidade());
                if (updated != 1) throw new IllegalStateException("Falha ao baixar estoque");
            }
            return new Order(id, user, revision, total, items, false);
        }));
        // O TransactionTemplate só retorna após o COMMIT. Não limpar antes disso.
        if (simulate) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
            "Falha simulada após COMMIT; repita com a mesma revisão, sem o cabeçalho de simulação");
        try {
            carts.cleanup(user, revision);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Pedido confirmado, limpeza pendente. Repita a mesma revisão.", e);
        }
        return order;
    }

    private Order find(String user, UUID revision) {
        var rows = jdbc.queryForList("SELECT id, total FROM pedidos WHERE usuario_id = ? AND carrinho_revisao = ?", user, revision);
        if (rows.isEmpty()) return null;
        var row = rows.get(0);
        long id = ((Number)row.get("id")).longValue();
        List<OrderItem> items = jdbc.query("""
            SELECT produto_id, quantidade, preco_unitario FROM itens_pedido
            WHERE pedido_id = ? ORDER BY produto_id
            """, (rs, n) -> new OrderItem(rs.getLong(1), rs.getInt(2), rs.getBigDecimal(3)), id);
        return new Order(id, user, revision, (BigDecimal)row.get("total"), items, true);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
