# Demonstração 6 — Recusa sem quórum e isolamento entre shards

Segue a [demonstração 5](demo-5-reintegracao.md). Usa dois terminais Bash abertos na pasta do projeto. O guião assume que o primary do shard 0 é a réplica 2, na época 2, e que os dois backups já foram reintegrados.

Vais provocar duas paragens no shard 0 para mostrar a recusa de escritas quando só resta o primary. O modelo do projeto tolera uma falha por shard. Este cenário mostra a recusa segura da escrita e a disponibilidade das escritas no outro shard.

## Terminal 2 — Confirmar o estado inicial

```bash
docker compose exec zk2 zkCli.sh -server localhost:2181
```

No prompt do ZooKeeper, escreve **uma linha de cada vez** e carrega em Enter.

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
get /tfd/shards/0/leader-ready
ls /tfd/replicas/1
get /tfd/shards/1/leader-ready
```

Confirma que o shard 0 tem `[1, 2, 3]`, líder `2:2` e prontidão `2:true`. O shard 1 deve ter as três réplicas registadas e a sua liderança pronta. Se o estado for diferente, confirma o estado do ensaio antes de parar os backups.

## Terminal 1 — Deixar o primary do shard 0 sozinho

```bash
curl -i http://localhost:8002/users/42/portfolio
curl -i http://localhost:8002/users/43/portfolio

docker compose stop shard0-r1 shard0-r3
docker compose ps -a
```

Anota os saldos iniciais. No Terminal 2, volta a executar estes comandos enquanto os backups estão parados.

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
```

Se necessário, espera alguns segundos e repete. Avança quando vires **`[2]`** e **`2:2`**.

## Terminal 1 — Comparar os dois pedidos pela mesma porta

Escolhe um identificador novo em cada ensaio. Os comandos geram um sufixo para evitar reutilizar um pedido anterior.

```bash
DEMO6_RUN="$(date +%s)-$$"
BUY42="{\"symbol\":\"ACME\",\"quantity\":1,\"requestId\":\"defesa-42-sem-quorum-$DEMO6_RUN\"}"
BUY43="{\"symbol\":\"ACME\",\"quantity\":1,\"requestId\":\"defesa-43-isolamento-$DEMO6_RUN\"}"

curl -i http://localhost:8002/users/42/buy \
  -H 'Content-Type: application/json' \
  -d "$BUY42"

curl -i http://localhost:8002/users/43/buy \
  -H 'Content-Type: application/json' \
  -d "$BUY43"

curl -i http://localhost:8002/users/42/portfolio
curl -i http://localhost:8002/users/42/trades
curl -i http://localhost:8002/users/43/portfolio
curl -i http://localhost:8002/users/43/trades
```

- **Conta 42, shard 0:** espera **`503 SHARD_UNAVAILABLE`**. O primary está ativo, mas falta um backup ativo para autorizar a escrita. A carteira mantém o saldo inicial deste passo e o histórico não contém o ID do pedido recusado.
- **Conta 43, shard 1:** espera **`200 OK`**. A mesma réplica de entrada encaminha a compra ao primary do shard 1. O histórico inclui a compra, o saldo diminui 100 € e a posição ACME aumenta uma unidade. Se a conta tinha 1.000 € e zero ações, fica com 900 € e uma ação.

Esta comparação demonstra a recusa de escritas sem duas réplicas sincronizadas (I14) e o isolamento entre shards (I15).

## Restaurar os backups

No Terminal 1:

```bash
docker compose start shard0-r1 shard0-r3
docker compose ps -a
```

No Terminal 2, repete as consultas até veres `[1, 2, 3]` e o líder `2:2`.

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
quit
```
