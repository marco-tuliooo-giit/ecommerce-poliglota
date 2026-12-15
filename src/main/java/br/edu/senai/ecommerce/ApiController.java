package br.edu.senai.ecommerce;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ApiController {
    private final CartService carts;
    private final CheckoutService checkout;
    private final SemanticService semantic;
    private final JdbcTemplate jdbc;

    public ApiController(CartService carts, CheckoutService checkout, SemanticService semantic, JdbcTemplate jdbc) {
        this.carts = carts; this.checkout = checkout; this.semantic = semantic; this.jdbc = jdbc;
    }

    
    @GetMapping("/health")
    public Map<String, Object> health() {
        if (!semantic.ready()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Indexando catálogo");
        return Map.of("status", "ok", "buscaSemantica", true);
    }

    @GetMapping("/produtos")
    public List<Map<String,Object>> products() {
        return jdbc.queryForList("SELECT * FROM produtos ORDER BY id");
    }

    @GetMapping("/produtos/busca-inteligente")
    public Object search(@RequestParam String q) { return semantic.search(q); }

    @GetMapping("/carrinhos/{usuarioId}")
    public CartService.Cart cart(@PathVariable String usuarioId) { return carts.get(usuarioId); }

    @PostMapping("/carrinhos/{usuarioId}/itens")
    public CartService.Cart add(@PathVariable String usuarioId, @RequestBody CartService.Item item) {
        return carts.change(usuarioId, item.produtoId(), item.quantidade(), true);
    }

    public record Quantity(int quantidade) {}
    @PutMapping("/carrinhos/{usuarioId}/itens/{produtoId}")
    public CartService.Cart quantity(@PathVariable String usuarioId, @PathVariable long produtoId, @RequestBody Quantity quantity) {
        return carts.change(usuarioId, produtoId, quantity.quantidade(), false);
    }

    @DeleteMapping("/carrinhos/{usuarioId}/itens/{produtoId}")
    public CartService.Cart delete(@PathVariable String usuarioId, @PathVariable long produtoId) {
        return carts.change(usuarioId, produtoId, 0, false);
    }

    public record CheckoutRequest(UUID revisao) {}
    @PostMapping("/checkout/{usuarioId}")
    public CheckoutService.Order checkout(@PathVariable String usuarioId, @RequestBody CheckoutRequest body,
        @RequestHeader(value="X-Demo-Fail-After-Commit", defaultValue="false") boolean simulate) {
        return checkout.checkout(usuarioId, body.revisao(), simulate);
    }

    @GetMapping("/pedidos/{usuarioId}")
    public List<Map<String,Object>> orders(@PathVariable String usuarioId) {
        CartService.key(usuarioId);
        return jdbc.queryForList("SELECT id, usuario_id, carrinho_revisao, criado_em, total FROM pedidos WHERE usuario_id = ? ORDER BY id", usuarioId);
    }
}
