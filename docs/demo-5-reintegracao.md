# Demonstração 5 — Reintegração da réplica 1

Segue a [demonstração 4](demo-4-compra-preservada.md) com a réplica 1 **ainda parada** e a réplica 2 como primary na época 2. Usa dois terminais Bash abertos na pasta do projeto.

## Terminal 1 — Criar uma entrada enquanto a réplica 1 está parada

```bash
docker compose ps -a

curl -i http://localhost:8002/users/42/buy \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"ACME","quantity":1,"requestId":"defesa-42-reintegracao-001"}'

curl -i http://localhost:8003/users/42/trades
curl -i http://localhost:8003/users/42/portfolio
```

Antes do POST, confirma que `shard0-r1` aparece como parado. Usa um `requestId` novo se já fizeste esta compra num ensaio. A compra deve devolver HTTP 200 e aparecer no histórico. Se a conta tinha 800 € e 2 ACME no fim da demonstração 4, fica com **700 € e 3 ACME**. A réplica 1 vai encontrar esta entrada em falta quando regressar.

## Terminal 1 — Voltar a arrancar a réplica 1

```bash
docker compose start shard0-r1
```

## Terminal 2 — Confirmar a reintegração no ZooKeeper

```bash
docker compose exec zk2 zkCli.sh -server localhost:2181
```

No prompt do ZooKeeper, escreve **uma linha de cada vez** e carrega em Enter.

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
get /tfd/shards/0/candidates/1
get /tfd/shards/0/candidates/2
```

Se a lista ainda mostrar `[2, 3]` ou o candidato 1 ainda não existir, espera alguns segundos e repete as consultas. Confirma estes resultados antes de sair com `quit`:

- A lista volta a mostrar **`[1, 2, 3]`**.
- O primary continua **`2:2`**. A réplica 1 regressou como backup.
- Os candidatos 1 e 2 têm a **mesma sequência final e os mesmos hashes**. A primeira linha identifica cada réplica e por isso é diferente. Se este guião foi feito depois de um arranque limpo com apenas as duas compras das demonstrações 2 e 5, a sequência final é `2`.

## Terminal 1 — Mostrar a confirmação nos logs

```bash
docker compose logs --since 5m shard0-r1 | grep 'reintegrada'
```

Mostra a mensagem mais recente, que indica até que entrada a réplica 1 recuperou. A lista de réplicas ativas, os resumos iguais e o log confirmam a reintegração. Uma consulta HTTP pela porta 8001 seria encaminhada para o primary atual.
