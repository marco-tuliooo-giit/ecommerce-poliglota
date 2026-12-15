# Arquitetura de persistência poliglota — E-commerce

## 1. Problema e decisão arquitetural

Carrinhos abandonados não justificam transações relacionais a cada clique. A PoC separa dados transitórios, dados críticos e índice derivado em três sistemas. Java 17/Spring Boot integra os componentes por HTTP, JDBC e Redis. Um pequeno serviço FastAPI transforma frases e descrições em vetores utilizando um modelo local multilíngue; não usa API comercial.

```mermaid
flowchart TD
    C[Cliente / Swagger] --> A[API REST Java]
    A -->|HSET, HGETALL, EXPIRE| R[(Redis: carrinho)]
    A -->|JDBC: catálogo e checkout| P[(PostgreSQL: fonte de verdade)]
    A -->|Descrições e consulta| E[Sentence Transformers - local]
    E -->|Vetores de 384 dimensões| A
    A -->|Upsert e Query: cosseno| Q[(Qdrant: índice derivado)]
    P -->|Descrições para indexação inicial| A
```

## 2. Modelos de armazenamento

### PostgreSQL 16

Produtos possuem identificador, categoria, nome, preço decimal, estoque inteiro não negativo e descrição. Pedidos têm identificador gerado, usuário, revisão UUID, data UTC conforme sessão do banco e total decimal. Itens possuem chave composta (pedido, produto), quantidade positiva e preço registrado na venda. Restrições PK, FK, CHECK e UNIQUE protegem invariantes mesmo sob concorrência. JDBC usa parâmetros vinculados e números monetários BigDecimal, não ponto flutuante.

### Redis 7

Cada hash `carrinho:{usuarioId}` armazena campos com IDs de produto e quantidade, além de `_rev` (identificador de revisão) e, durante checkout, `_frozen`. Scripts Lua tornam a edição, atualização de revisão e TTL operações atômicas no próprio Redis. O TTL de 86400 s é renovado em interações do usuário. A remoção do último item elimina o hash. Não existe acesso a JDBC nos métodos de carrinho; preço, existência e disponibilidade só são validados no checkout. Redis usa AOF com fsync a cada segundo e volume, o que reduz perdas mas não garante durabilidade absoluta de cada clique. Essa tolerância é aceitável para estado volátil, não para pedidos.

### Qdrant

Na inicialização, a API lê o catálogo relacional e utiliza o modelo `sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2` para converter descrições em vetores normalizados de 384 dimensões. Cada vetor usa ID relacional estável e payload (nome, descrição e categoria). O índice `produtos_v1` utiliza a métrica Cosine; o upsert por ID permite repetir a indexação sem duplicar pontos. A consulta em linguagem natural passa pelo mesmo modelo e o Qdrant retorna 3 vizinhos com pontuação. Não há pesquisa LIKE, correspondência manual de palavras ou embeddings fictícios. Preço e estoque não são indexados para evitar informação financeira desatualizada. A indexação é inicial/reexecutada ao subir a API; um CRUD de catálogo futuro precisaria de eventos de atualização e exclusão.

## 3. CAP e consistência

O Teorema CAP trata de um sistema distribuído que sofre partição de rede: nesse momento, não é possível garantir simultaneamente consistência forte (C) e disponibilidade de todas as requisições (A). Nenhum dos três bancos está replicado neste Compose. CA abaixo descreve o nó único em condições normais de conectividade; não é garantia de A durante partições, nem classificação universal do produto.

| Banco | Classificação e escolha | Modelo |
|---|---|---|
| PostgreSQL | CA em nó único, sem tolerância a partição; no desenho de um cluster com primário e replicação síncrona, prioridade CP: é preferível rejeitar checkout a aceitar gravação divergente. | ACID transacional, com bloqueio pessimista, WAL e restrições. |
| Redis | CA no nó único para operações atendidas pelo primário; se distribuído com réplicas assíncronas, há tendência de disponibilidade e estado eventualmente consistente (AP em certas configurações, não garantia). Neste protótipo, se o nó falha, o carrinho fica indisponível. | Estado volátil próximo de BASE no domínio; comandos e scripts são atômicos localmente, mas durabilidade é limitada. |
| Qdrant | CA em nó único acessível. Em cluster seria possível privilegiar AP para busca aproximada/índice derivado, com réplicas e leitura eventual, ou exigir maior consistência com quórum; não é intrinsecamente AP. | Índice derivado reconstruível, estratégia BASE no sistema, upsert e consulta individuais. |

ACID significa atomicidade, consistência de invariantes, isolamento e durabilidade. BASE caracteriza disponibilidade básica, estado flexível e consistência eventual; não equivale à falta total de atomicidade. A aplicação aceita perda temporária de busca/carrinho, mas o estoque nunca é decidido pelo índice vetorial nem pelo Redis. Em uma falha de PostgreSQL, o checkout falha fechado. O arranjo não fornece alta disponibilidade real e não equivale a um cluster distribuído replicado.

## 4. Checkout transacional e concorrência

```mermaid
sequenceDiagram
    participant U as Cliente
    participant A as API
    participant R as Redis
    participant P as PostgreSQL
    U->>A: checkout(usuario, revisao)
    A->>R: HGETALL (snapshot e TTL)
    A->>P: BEGIN e advisory lock do usuário
    A->>P: SELECT pedido por usuario+revisao
    alt pedido já existe
        P-->>A: pedido existente
        A->>P: COMMIT (sem nova baixa)
    else pedido novo
        A->>R: Congela se revisão ainda igual (Lua CAS)
        A->>P: SELECT ... FOR UPDATE (IDs crescentes)
        alt estoque insuficiente / produto inexistente
            A->>R: Descongela mesma revisão (sem apagar itens)
            A->>P: ROLLBACK
            A-->>U: 409
        else estoque suficiente
            A->>P: INSERT pedido e itens
            A->>P: UPDATE estoque
            A->>P: COMMIT
        end
    end
    opt pedido confirmado
        A->>R: DEL condicionado à revisão (Lua)
        A-->>U: pedido confirmado
    end
```

O lock transacional por usuário serializa checkouts simultâneos do mesmo usuário e é liberado ao terminar a transação. SELECT FOR UPDATE bloqueia cada produto em ordem crescente de ID; dois compradores da última unidade não podem aprová-la em paralelo. O segundo espera e observa o novo estoque. Todos os produtos são validados antes dos INSERTs e baixas. Se alguma operação falhar, TransactionTemplate reverte toda a transação. A atualização inclui condição de estoque suficiente, além da restrição CHECK.

O congelamento CAS detecta edições concorrentes entre snapshot e início da transação e impede mutações durante o checkout. Se a validação de estoque falhar, a marca de congelamento é removida enquanto o lock relacional ainda está ativo; os itens e a revisão permanecem. Falha inesperada ou resultado de commit desconhecido mantém o congelamento para retomada segura. O cliente deve consultar e repetir a revisão, não recriar a compra. Se o hash expirar antes de qualquer confirmação e não houver pedido, a revisão não poderá ser processada; o usuário deverá montar outro carrinho.

## 5. Escrita dupla, idempotência e recuperação

Não existe transação ACID global entre os três bancos. A fonte de verdade da compra é a linha de pedido confirmada no PostgreSQL, identificada pela restrição UNIQUE(usuario_id, carrinho_revisao). O UUID da revisão é entregue pelo GET/POST do carrinho e deve permanecer estável nos retries de checkout.

| Falha | Estado | Recuperação |
|---|---|---|
| Antes do COMMIT | Nenhum pedido confirmado/baixa definitiva; hash preservado (pode estar congelado) | Repetir a revisão. |
| COMMIT confirmado, antes de DEL | Pedido existe; hash pode continuar congelado | Retry busca a restrição de identidade e retorna pedido existente, sem nova baixa; tenta DEL. |
| DEL executado, resposta perdida | Pedido existe e hash não existe | Retry com a revisão original consulta o mesmo pedido; DEL é no-op. |
| Redis indisponível após COMMIT | Pedido permanece válido | API retorna erro 503; novo retry quando Redis voltar. |
| Nova revisão após pedido prévio | Outro carrinho pode existir | DEL condicional não apaga a revisão nova. |

O comando DEL é executado somente após TransactionTemplate retornar do COMMIT (inclusive nos retries sem nova baixa). O Lua compara a revisão, evitando que uma resposta atrasada apague outro carrinho. Uma falha artificial de demonstração interrompe o fluxo depois do COMMIT, antes do DEL e da resposta de sucesso. É controlada por configuração local e não representa teste de desligamento físico.

A idempotência protege a mesma revisão, inclusive se o Redis perder o hash. O cliente deve preservar o UUID enviado no checkout; se criar deliberadamente outra revisão, ela representa uma nova intenção de compra. A recuperação de revisões antigas do AOF após falha abrupta não assegura uma experiência de carrinho consistente, mas a restrição relacional impede repetir o pedido com a mesma revisão. A limpeza é feita por retry do cliente; na ausência de retry, o TTL elimina o hash em até 24 horas de inatividade. Não há worker/outbox transacional implementado. Em produção, uma tabela outbox gravada no mesmo COMMIT com worker de retry permitiria limpeza proativa independente do cliente, também com CAS. A PoC não realiza cobranças reais: a prevenção demonstrada refere-se a pedidos/baixas duplicados. Um provedor de pagamento futuro deve aceitar a mesma chave de idempotência do pedido e conciliação de estados; não se deve afirmar exatamente uma cobrança externa só por usar UNIQUE.

## 6. Limitações e operação

- O índice Qdrant é derivado e pode ficar temporariamente desatualizado; não é fonte de preço ou estoque.
- Não há replicação, failover, transação distribuída, medição de latência nem garantia de disponibilidade sob partição.
- AOF everysec pode perder mudanças recentes em uma queda abrupta. Persistência relacional usa configuração padrão durável do PostgreSQL, dependente de armazenamento confiável.
- Não há login, autorização por usuário, gateway de pagamentos, HTTPS ou gerenciamento de segredos de produção. A porta é publicada apenas no loopback local; os endpoints e IDs são de demonstração.
- O modelo de embeddings é multilingual e executa em CPU; qualidade semântica precisa ser avaliada empiricamente com amostras. Scores não representam probabilidade.
- Testes HTTP e procedimento de apresentação acompanham a entrega. A execução com Docker e o modelo não foi realizada no ambiente de elaboração; os resultados devem ser coletados no ambiente do estudante.

## Referências técnicas

- PostgreSQL 16, Explicit Locking: https://www.postgresql.org/docs/16/explicit-locking.html
- Redis, HSET: https://redis.io/docs/latest/commands/hset/
- Redis, EXPIRE: https://redis.io/docs/latest/commands/expire/
- Qdrant, Search: https://qdrant.tech/documentation/concepts/search/
- Sentence Transformers, Pretrained Models: https://sbert.net/docs/sentence_transformer/pretrained_models.html
- Docker Compose: https://docs.docker.com/compose/
- Gilbert, S.; Lynch, N. Brewer's conjecture and the feasibility of consistent, available, partition-tolerant web services. ACM SIGACT News, 2002.
