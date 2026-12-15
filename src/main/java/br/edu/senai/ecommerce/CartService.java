package br.edu.senai.ecommerce;

import java.util.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CartService {
    private static final String REV = "_rev";
    private static final String FROZEN = "_frozen";
    private static final String TTL = "86400";
    private final StringRedisTemplate redis;

    public CartService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public record Cart(String usuarioId, String revisao, boolean checkoutPendente,
                       Map<Long, Integer> itens) {}
    public record Item(long produtoId, int quantidade) {}

    // A atualização de quantidade, a nova revisão e o TTL são uma única operação Redis.
    private static final DefaultRedisScript<Long> MUTATE = new DefaultRedisScript<>("""
        if redis.call('HGET', KEYS[1], '_frozen') then return -1 end
        local field = ARGV[1]
        local quantity = tonumber(ARGV[2])
        if ARGV[3] == 'add' then
            quantity = quantity + tonumber(redis.call('HGET', KEYS[1], field) or '0')
        end
        if quantity > 10000 then return -2 end
        if quantity > 0 and not redis.call('HGET', KEYS[1], field)
            and redis.call('HLEN', KEYS[1]) >= 101 then return -3 end
        if quantity == 0 then
            redis.call('HDEL', KEYS[1], field)
        else
            redis.call('HSET', KEYS[1], field, quantity)
        end
        local count = redis.call('HLEN', KEYS[1])
        local hasRevision = redis.call('HEXISTS', KEYS[1], '_rev')
        if count == hasRevision then
            redis.call('DEL', KEYS[1])
        else
            redis.call('HSET', KEYS[1], '_rev', ARGV[4])
            redis.call('EXPIRE', KEYS[1], ARGV[5])
        end
        return 1
        """, Long.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> READ = new DefaultRedisScript<>("""
        local data = redis.call('HGETALL', KEYS[1])
        if #data > 0 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
        return data
        """, List.class);

    private static final DefaultRedisScript<Long> FREEZE = new DefaultRedisScript<>("""
        if redis.call('HGET', KEYS[1], '_rev') ~= ARGV[1] then return 0 end
        redis.call('HSET', KEYS[1], '_frozen', ARGV[1])
        redis.call('EXPIRE', KEYS[1], ARGV[2])
        return 1
        """, Long.class);

    private static final DefaultRedisScript<Long> UNFREEZE = new DefaultRedisScript<>("""
        if redis.call('HGET', KEYS[1], '_rev') == ARGV[1]
          and redis.call('HGET', KEYS[1], '_frozen') == ARGV[1] then
            return redis.call('HDEL', KEYS[1], '_frozen')
        end
        return 0
        """, Long.class);

    private static final DefaultRedisScript<Long> CLEANUP = new DefaultRedisScript<>("""
        if redis.call('HGET', KEYS[1], '_rev') == ARGV[1] then
            return redis.call('DEL', KEYS[1])
        end
        return 0
        """, Long.class);

    public static String key(String user) {
        if (user == null || !user.matches("[A-Za-z0-9_.-]{1,80}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "usuarioId inválido");
        return "carrinho:" + user;
    }

    public Cart get(String user) {
        List<?> raw = redis.execute(READ, List.of(key(user)), TTL);
        Map<Long, Integer> items = new TreeMap<>();
        String revision = null;
        boolean frozen = false;
        if (raw != null) {
            for (int i = 0; i < raw.size(); i += 2) {
                String field = (String) raw.get(i), value = (String) raw.get(i + 1);
                if (REV.equals(field)) revision = value;
                else if (FROZEN.equals(field)) frozen = true;
                else items.put(Long.parseLong(field), Integer.parseInt(value));
            }
        }
        return new Cart(user, revision, frozen, items);
    }

    public Cart change(String user, long product, int quantity, boolean add) {
        if (product <= 0 || quantity < (add ? 1 : 0) || quantity > 10000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Produto ou quantidade inválida (limite 10000)");
        Long result = redis.execute(MUTATE, List.of(key(user)), Long.toString(product),
            Integer.toString(quantity), add ? "add" : "set", UUID.randomUUID().toString(), TTL);
        if (Long.valueOf(-1).equals(result))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Checkout pendente; repita o checkout com a mesma revisão");
        if (!Long.valueOf(1).equals(result))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Limite de itens ou quantidade excedido");
        return get(user);
    }

    public boolean freeze(String user, UUID revision) {
        return Long.valueOf(1).equals(redis.execute(FREEZE, List.of(key(user)), revision.toString(), TTL));
    }

    public void unfreeze(String user, UUID revision) {
        redis.execute(UNFREEZE, List.of(key(user)), revision.toString());
    }

    public void cleanup(String user, UUID revision) {
        redis.execute(CLEANUP, List.of(key(user)), revision.toString());
    }
}
