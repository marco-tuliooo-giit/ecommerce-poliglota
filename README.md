# E-commerce com persistência poliglota

**Faculdade SENAI Fatesg — TADS | Gestão de Banco de Dados**  
**Atividade Prática de Recuperação Final — Prof. Ramyres Pereira Aquino**

PoC de e-commerce em Java 17/Spring Boot com PostgreSQL 16, Redis 7, Qdrant e um serviço auxiliar local de embeddings multilíngues. O catálogo contém 20 produtos. Swagger UI é a interface de demonstração da API; não há interface de loja nem integração financeira real.

## 1. Executar no Windows (PowerShell)

Instale e abra o Docker Desktop (Linux containers). Extraia o ZIP, abra um terminal na pasta que contém `docker-compose.yml` e execute:

```powershell
Copy-Item .env.example .env
docker compose config
docker compose up -d --build
docker compose ps
docker compose logs -f api
```

A primeira construção baixa os pacotes Maven, imagens e o modelo de embeddings (~centenas de MB; a imagem CPU pode ocupar alguns GB). Reserve vários GB de disco e idealmente 8 GB de RAM. Não é preciso instalar Java/Maven/Python no host para subir a aplicação. A conexão de internet é necessária para construir pela primeira vez. Aguarde a mensagem **Catálogo vetorial pronto**; pressione Ctrl+C apenas para sair dos logs.

- Swagger: http://localhost:8080/swagger-ui/index.html
- Saúde: http://localhost:8080/health
- Catálogo: http://localhost:8080/produtos

Somente a API está publicada na interface local 127.0.0.1; os bancos e o modelo se comunicam pela rede Compose. A senha de demonstração do arquivo .env deve ser trocada em qualquer outro ambiente. O sistema não implementa autenticação de usuários, processamento real de cartão ou cobrança: os IDs são fictícios e a PoC é de uso local.

## 2. Endpoints

| Método | Rota | Corpo/resultado |
|---|---|---|
| GET | /health | sinaliza índice pronto |
| GET | /produtos | catálogo com estoque atual (PostgreSQL) |
| GET | /carrinhos/{usuarioId} | itens, revisão e estado (Redis) |
| POST | /carrinhos/{usuarioId}/itens | {"produtoId":1,"quantidade":2}, soma quantidade |
| PUT | /carrinhos/{usuarioId}/itens/{produtoId} | {"quantidade":3}, substitui; zero remove |
| DELETE | /carrinhos/{usuarioId}/itens/{produtoId} | remove item |
| POST | /checkout/{usuarioId} | {"revisao":"UUID obtido no carrinho"} |
| GET | /pedidos/{usuarioId} | pedidos confirmados |
| GET | /produtos/busca-inteligente?q=... | Top 3 via similaridade de cosseno |

O identificador de usuário pode ter letras, números, ponto, hífen e sublinhado. Todo carrinho tem a revisão gerada pelo servidor; cada mudança gera nova revisão. O preço e estoque oficiais são verificados somente no checkout, portanto inserir um ID de produto inexistente é propositalmente aceito no carrinho, mas rejeitado ao fechar pedido.

## 3. Demonstração no PowerShell

```powershell
$base = 'http://localhost:8080'
$u = 'aluno-' + (Get-Random)
$c = Invoke-RestMethod -Method Post -Uri "$base/carrinhos/$u/itens" -ContentType 'application/json' -Body '{"produtoId":1,"quantidade":2}'
$c | ConvertTo-Json
$c = Invoke-RestMethod -Method Put -Uri "$base/carrinhos/$u/itens/1" -ContentType 'application/json' -Body '{"quantidade":3}'
docker compose exec redis redis-cli HGETALL "carrinho:$u"
docker compose exec redis redis-cli TTL "carrinho:$u"
$body = @{ revisao = $c.revisao } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$base/checkout/$u" -ContentType 'application/json' -Body $body
Invoke-RestMethod -Method Post -Uri "$base/checkout/$u" -ContentType 'application/json' -Body $body
Invoke-RestMethod "$base/carrinhos/$u"
Invoke-RestMethod "$base/pedidos/$u"
$q = [Uri]::EscapeDataString('presente para alguém que gosta de acampar no frio')
Invoke-RestMethod "$base/produtos/busca-inteligente?q=$q" | ConvertTo-Json -Depth 5
```

A segunda chamada de checkout deve retornar o mesmo pedido com `repetido: true`. O TTL esperado após interação é de até 86400 segundos. Uma consulta de carrinho existente, alteração de quantidade ou início de checkout renova a expiração.

## 4. Testes integrados

Com Docker ativo, catálogo limpo e Python 3 instalado no host:

```powershell
python tests/teste_integracao.py
```

O teste verifica seed, manipulação, checkout, repetição, rollback por falta de estoque, simulação de erro entre COMMIT e DEL, revisão nova preservada, compra concorrente da última unidade e busca inteligente. Os testes alteram o estoque; para repetir a suíte completa é necessário restaurar o estado inicial. A simulação requer `DEMO_FAILURE_ENABLED=true` no ambiente da API (padrão local). Asserções indicam sucesso **somente após a execução**.

### Evidência de isolamento do PostgreSQL

Com a API já pronta, pare somente PostgreSQL:

```powershell
docker compose stop postgres
$u2 = 'isolamento-' + (Get-Random)
Invoke-RestMethod -Method Post -Uri "$base/carrinhos/$u2/itens" -ContentType 'application/json' -Body '{"produtoId":2,"quantidade":1}'
Invoke-RestMethod "$base/carrinhos/$u2"
docker compose start postgres
```

As duas operações de carrinho devem continuar funcionando, pois não invocam JDBC. Aguarde PostgreSQL ficar saudável antes de testar checkout. A busca vetorial já indexada também não depende de leitura relacional.

### Conferir SQL e persistência

```powershell
docker compose exec postgres psql -U ecommerce -d ecommerce -c "SELECT id,nome,estoque FROM produtos ORDER BY id"
docker compose exec postgres psql -U ecommerce -d ecommerce -c "SELECT * FROM pedidos ORDER BY id"
docker compose exec postgres psql -U ecommerce -d ecommerce -c "SELECT * FROM itens_pedido ORDER BY pedido_id,produto_id"
docker compose exec redis redis-cli TTL "carrinho:$u2"
```

Os scripts SQL são executados apenas na primeira inicialização do volume PostgreSQL. Para parar sem perder dados: `docker compose down`. **Para apagar todos os dados de teste** e reconstruir um cenário limpo: `docker compose down -v`, seguido de `docker compose up -d --build`. Não use esse comando se quiser preservar pedidos.

## 5. Diagnóstico

- Docker não conecta: abra Docker Desktop e aguarde o engine Linux.
- Porta 8080 ocupada: altere a porta do host em docker-compose.yml (ex.: 8081:8080 preservando 127.0.0.1), ajuste BASE_URL e URLs.
- Falha de download: verifique acesso às imagens Docker, Maven Central, PyTorch e Hugging Face.
- Saúde 503: consulte `docker compose logs api embeddings qdrant`; aguarde indexação.
- Checkout 409: consulte o carrinho, ajuste estoque/IDs/quantidades e use a revisão mais recente. Se checkout estiver pendente, repita a revisão exibida.
- Checkout 503 após COMMIT: não gere outro carrinho; repita a mesma revisão sem cabeçalho de simulação.

Consulte ARQUITETURA.md para detalhes e DEFESA.md para roteiro de apresentação.

**Validação da entrega:** código e testes preparados; o ambiente de criação não dispõe de Docker/Maven nem acesso aos repositórios públicos para executar a suíte. Execute os passos acima e registre os resultados reais antes de entregar ao professor.
