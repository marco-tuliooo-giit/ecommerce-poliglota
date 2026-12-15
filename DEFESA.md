# Roteiro de defesa — até 5 minutos

Antes de gravar, suba o ambiente, aguarde a indexação e execute os testes. Registre apenas resultados observados, sem inventar saídas. Utilize Swagger ou PowerShell.

| Tempo | Demonstração |
|---|---|
| 0:00–0:40 | Mostrar docker compose ps, arquitetura e catálogo com 20 produtos. |
| 0:40–1:30 | Criar carrinho, alterar quantidade, mostrar HGETALL e TTL no Redis. Explicar por que nenhum pedido ou consulta relacional decorre da manipulação. |
| 1:30–2:30 | Checkout válido e repetição com mesma revisão. Mostrar pedido único e baixa única. |
| 2:30–3:20 | Executar rollback e corrida pelo último item usando script de teste com seed limpo. |
| 3:20–4:10 | Busca por “presente para alguém que gosta de acampar no frio”. Mostrar Top 3 e scores. |
| 4:10–5:00 | Explicar falha simulada após COMMIT, retry, DEL condicionado e CAP. |

### Perguntas frequentes

- **Por que três bancos?** Diferentes padrões de acesso e requisitos de consistência; PostgreSQL confirma compras, Redis absorve alterações efêmeras, Qdrant indexa conteúdo semântico.
- **Por que FOR UPDATE?** O bloqueio de linha impede dois checkouts simultâneos de validar o mesmo estoque antigo. Ordenar IDs diminui deadlocks.
- **Por que não consultar produtos no carrinho?** A regra de isolamento é estrita; a validade e preço são confirmados no checkout.
- **Como funciona o TTL?** A expiração de 86400 segundos é renovada em cada interação. Carrinhos abandonados somem sem cron.
- **Como funciona a busca?** O mesmo modelo converte descrições e consulta em vetores de 384 dimensões. Qdrant calcula similaridade de cosseno e retorna os três vizinhos.
- **E se faltar energia entre COMMIT e DEL?** O pedido já existe no PostgreSQL. O mesmo usuário e revisão identificam a compra. O retry recupera o resultado e tenta apagar somente aquele hash.
- **É ACID nos três bancos?** Não. A transação ACID é relacional; Redis é volátil e o índice é derivado. A coordenação usa idempotência e retry, não transação distribuída.
- **CAP significa escolher dois no Docker?** Não. A escolha C/A ocorre sob partição em sistema distribuído. O Compose utiliza instâncias únicas, sem alta disponibilidade.
