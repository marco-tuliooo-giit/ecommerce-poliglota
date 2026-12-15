"""Testes HTTP com biblioteca padrão. Exige ambiente Docker já inicializado e seed limpo."""
import concurrent.futures
import json
import os
import time
import uuid
import urllib.request
import urllib.error
import urllib.parse

BASE = os.getenv("BASE_URL", "http://localhost:8080").rstrip("/")
PREFIX = "teste-" + uuid.uuid4().hex[:10]

def request(method, path, body=None, expected=200, headers=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method,
                                 headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=120) as response:
            status, payload = response.status, response.read()
    except urllib.error.HTTPError as e:
        status, payload = e.code, e.read()
    assert status in ([expected] if isinstance(expected, int) else expected), (method, path, status, payload.decode())
    return status, json.loads(payload) if payload else None

def stock(product):
    return next(p["estoque"] for p in request("GET", "/produtos")[1] if p["id"] == product)

def add(user, product, qty):
    return request("POST", f"/carrinhos/{user}/itens", {"produtoId": product, "quantidade": qty})[1]

def cart(user):
    return request("GET", f"/carrinhos/{user}")[1]

def orders(user):
    return request("GET", f"/pedidos/{user}")[1]

def checkout(user, rev, expected=200, simulate=False):
    headers = {"X-Demo-Fail-After-Commit": "true"} if simulate else {}
    return request("POST", f"/checkout/{user}", {"revisao": rev}, expected, headers)

def main():
    for i in range(60):
        try:
            request("GET", "/health")
            break
        except (OSError, AssertionError):
            if i == 59:
                raise
            time.sleep(5)
    assert len(request("GET", "/produtos")[1]) >= 15
    print("OK 1: ambiente e seed")
    user = PREFIX + "-normal"
    initial = stock(1)
    assert initial >= 3, "Use seed limpo"
    c = add(user, 1, 2)
    
    assert c["itens"] == {"1": 2}
    c = request("PUT", f"/carrinhos/{user}/itens/1", {"quantidade": 3})[1]
    assert c["itens"] == {"1": 3} and stock(1) == initial
    c = add(user, 999999, 1)  # o produto desconhecido não consulta PostgreSQL
    assert c["itens"]["999999"] == 1
    c = request("DELETE", f"/carrinhos/{user}/itens/999999")[1]
    print("OK 2: carrinho, alteração, remoção, estoque inalterado")
    order = checkout(user, c["revisao"])[1]
    assert not order["repetido"] and stock(1) == initial - 3 and not cart(user)["itens"]
    repeat = checkout(user, c["revisao"])[1]
    assert repeat["repetido"] and repeat["pedidoId"] == order["pedidoId"] and len(orders(user)) == 1
    assert stock(1) == initial - 3
    print("OK 3: checkout, remoção e idempotência")

    user = PREFIX + "-rollback"
    before1, before2 = stock(1), stock(2)
    assert before1 >= 1
    add(user, 1, 1)
    c = add(user, 2, before2 + 1)
    checkout(user, c["revisao"], 409)
    assert stock(1) == before1 and stock(2) == before2 and not orders(user)
    assert cart(user)["itens"] == c["itens"] and not cart(user)["checkoutPendente"]
    print("OK 4: rollback, estoque preservado e carrinho intacto")

    user = PREFIX + "-falha"
    before = stock(3)
    assert before >= 1
    c = add(user, 3, 1)
    checkout(user, c["revisao"], 503, simulate=True)
    assert stock(3) == before - 1 and len(orders(user)) == 1 and cart(user)["checkoutPendente"]
    request("POST", f"/carrinhos/{user}/itens", {"produtoId": 4, "quantidade": 1}, 409)
    resumed = checkout(user, c["revisao"])[1]
    assert resumed["repetido"] and stock(3) == before - 1 and len(orders(user)) == 1 and not cart(user)["itens"]
    # Uma repetição antiga não deve excluir o carrinho mais novo.
    new_cart = add(user, 4, 1)
    checkout(user, c["revisao"])
    assert cart(user)["revisao"] == new_cart["revisao"]
    print("OK 5: falha entre COMMIT e DEL, retry e proteção de revisão nova")

    assert stock(20) == 1, "Teste concorrente requer produto 20 com estoque inicial igual a 1"
    users = [PREFIX + "-raceA", PREFIX + "-raceB"]
    revs = [add(u, 20, 1)["revisao"] for u in users]
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(lambda pair: checkout(*pair, expected=[200, 409]), zip(users, revs)))
    assert sorted(r[0] for r in results) == [200, 409] and stock(20) == 0
    assert sum(len(orders(u)) for u in users) == 1
    print("OK 6: concorrência, apenas uma compra do último item")
    q = urllib.parse.urlencode({"q": "presente para alguém que gosta de acampar no frio"})
    hits = request("GET", "/produtos/busca-inteligente?" + q)[1]
    assert len(hits) == 3 and any(h["categoria"] == "Camping" for h in hits)
    assert all(-1.001 <= h["similaridade"] <= 1.001 for h in hits)
    assert all(hits[i]["similaridade"] >= hits[i+1]["similaridade"] for i in range(2))
    print("OK 7: Top 3 por cosseno:", [(h["nome"], h["similaridade"]) for h in hits])
    print("Todos os cenários HTTP passaram. Faça também os testes manuais de TTL e isolamento.")

if __name__ == "__main__":
    main()
