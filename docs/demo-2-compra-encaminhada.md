# Demonstração 2 — Encaminhamento e compra através de um backup

Segue primeiro a [demonstração 1](demo-1-arranque.md). Os resultados abaixo assumem o primary do shard 0 na réplica 1 e a conta 42 com 1.000 € e zero ações. Confirma que a réplica 2 é backup antes de começares para poderes demonstrar o encaminhamento da compra.

## Terminal 1 — Encaminhar uma leitura para outro shard

```bash
curl -i http://localhost:8002/users/43/portfolio
```

A porta 8002 pertence à réplica 2 do shard 0. A conta 43 pertence ao shard 1 porque é ímpar. A resposta deve ser HTTP 200, com `userId` igual a `43`.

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
