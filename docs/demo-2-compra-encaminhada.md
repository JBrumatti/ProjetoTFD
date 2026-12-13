# Demonstração 2 — Encaminhamento e compra através de um backup

Segue primeiro a [demonstração 1](demo-1-arranque.md). Os resultados abaixo assumem o primary do shard 0 na réplica 1 e a conta 42 com 1.000 € e zero ações. Confirma que a réplica 2 é backup antes de começares para poderes demonstrar o encaminhamento da compra.

## Terminal 1 — Encaminhar uma leitura para outro shard

```bash
curl -i http://localhost:8002/users/43/portfolio
```

A porta 8002 pertence à réplica 2 do shard 0. A conta 43 pertence ao shard 1 porque é ímpar. A resposta deve ser HTTP 200, com `userId` igual a `43`.

## Terminal 2 — Ver a sequência antes da compra

```bash
docker compose exec zk1 zkCli.sh -server localhost:2181
```

No prompt do ZooKeeper, escreve **uma linha de cada vez** e carrega em Enter.

```text
get /tfd/shards/0/candidates/1
get /tfd/shards/0/candidates/2
get /tfd/shards/0/candidates/3
```

A primeira linha de cada resposta é o ID da réplica. A segunda é a última sequência gravada e as seguintes são os hashes cumulativos do log. Anota a sequência inicial. Num arranque limpo, os três candidatos mostram sequência `0` e o mesmo hash do log vazio. Mantém o `zkCli` aberto.

## Terminal 1 — Comprar duas ações ACME através do backup

```bash
BUY='{"symbol":"ACME","quantity":2,"requestId":"defesa-42-compra-001"}'

curl -i http://localhost:8002/users/42/buy \
  -H 'Content-Type: application/json' \
  -d "$BUY"
```

Se já executaste esta compra num ensaio e queres fazer uma compra nova, escolhe um `requestId` novo antes de enviar o pedido. Guarda o corpo `BUY` no mesmo terminal para poderes repetir exatamente o pedido numa demonstração de idempotência.

A compra deve devolver HTTP 200. No estado inicial descrito acima, o preço unitário é 100 €, o total é 200 € e o saldo resultante é 800 €.

## Terminal 1 — Conferir a carteira e o histórico

```bash
curl -i http://localhost:8001/users/42/portfolio
curl -i http://localhost:8003/users/42/trades
```

Mostra os **800 €**, as **2 ações ACME** e a entrada no histórico com o mesmo `requestId` da compra. A última consulta entra pela réplica 3 e é encaminhada ao primary.

## Terminal 2 — Confirmar que as três réplicas gravaram a compra

No mesmo prompt do ZooKeeper, volta a executar estes comandos, um de cada vez.

```text
get /tfd/shards/0/candidates/1
get /tfd/shards/0/candidates/2
get /tfd/shards/0/candidates/3
```

Confirma que a sequência avançou uma posição em relação à que anotaste antes da compra e que os três candidatos têm os mesmos hashes. Num arranque limpo, a sequência passa de `0` para `1`. Se alguma réplica ainda publicar o valor anterior, espera alguns segundos e volta a consultar.

Mostra ao professor a sequência e o último hash de cada réplica. A comparação usa o progresso publicado por **cada réplica** a partir do seu log local. As consultas HTTP à carteira e ao histórico são atendidas pelo primary.

Escreve `quit` para sair do ZooKeeper e segue para a [demonstração 3](demo-3-falha-e-eleicao.md).
