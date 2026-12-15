# Validação antes da entrega

## Checagens realizadas no ambiente de elaboração

| Checagem | Resultado |
|---|---|
| Parser Java (nível de linguagem 17) nos cinco arquivos .java | OK — apenas análise sintática, sem resolução das dependências |
| Sintaxe dos dois arquivos Python | OK |
| Leitura dos arquivos YAML e XML (Compose, configuração e POM) | OK — não substitui docker compose config |
| Contagem de produtos no seed | 20 |
| Cinco scripts Lua de carrinho (edição, leitura, congelamento, descongelamento, limpeza) | OK em interpretador Lua com armazenamento Redis simulado: revisão, TTL, bloqueio de edição e remoção condicional |

## Pendências de execução real

O ambiente de elaboração não forneceu Docker ou Maven, e o acesso ao Maven Central não foi possível. Assim, **não houve compilação Maven, criação de contêineres, execução do PostgreSQL, Redis, Qdrant, geração real de embeddings nem execução dos testes HTTP** neste ambiente.

Execute `docker compose up -d --build` e, após a mensagem de catálogo pronto, `python tests/teste_integracao.py`. Siga os testes manuais descritos no README. Os resultados esperados não são evidência de execução. A defesa deve usar as saídas reais do ambiente do estudante.
