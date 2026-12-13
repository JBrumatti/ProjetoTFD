# Demonstração 4 — Compra preservada e retry sem segundo débito

Segue a [demonstração 3](demo-3-falha-e-eleicao.md). Mantém a réplica 1 parada e confirma que a réplica 2 é o primary do shard 0 na época 2. Usa o mesmo terminal Bash da [demonstração 2](demo-2-compra-encaminhada.md), onde guardaste o corpo do pedido na variável `BUY`.

## 1. Consultar o histórico antes de repetir a compra

```bash
curl -i http://localhost:8003/users/42/trades
```

Espera HTTP 200 e procura a compra original no histórico. O `tradeId` e o `requestId` devem coincidir com os da demonstração 2. A réplica 3 encaminha esta leitura para o novo primary, a réplica 2. Como a compra já aparece **antes do retry**, podes mostrar que sobreviveu à falha da réplica 1.

## 2. Repetir exatamente o pedido original

```bash
printf '%s\n' "$BUY"

curl -i http://localhost:8003/users/42/buy \
  -H 'Content-Type: application/json' \
  -d "${BUY:?Recupera primeiro o corpo original da compra}"
```

O `printf` mostra o JSON que vais reenviar. Se abriste outro terminal, volta a definir `BUY` com o corpo que usaste na demonstração 2, incluindo o mesmo `requestId`. A resposta deve ser HTTP 200 com o mesmo `tradeId` e os mesmos dados da compra original.

## 3. Confirmar que houve um único débito

```bash
curl -i http://localhost:8003/users/42/portfolio
curl -i http://localhost:8003/users/42/trades
```

No cenário com saldo inicial de 1.000 € e compra de duas ações ACME, a carteira continua com **800 € e 2 ACME**. No histórico, mostra que há **uma única entrada com o `requestId` da compra**.

## 4. Reutilizar o mesmo `requestId` com uma quantidade diferente

Cria outro JSON a partir de `BUY`. A substituição abaixo muda a quantidade de 2 para 3 e mantém o identificador original, mesmo que o tenhas personalizado na demonstração 2.

```bash
BUY_CONFLICT=${BUY/\"quantity\":2/\"quantity\":3}
printf '%s\n' "$BUY_CONFLICT"

curl -i http://localhost:8003/users/42/buy \
  -H 'Content-Type: application/json' \
  -d "$BUY_CONFLICT"

curl -i http://localhost:8003/users/42/portfolio
curl -i http://localhost:8003/users/42/trades
```

Confirma no JSON impresso que a quantidade é `3` e que o `requestId` coincide com o da compra original. Espera **HTTP `409 Conflict`** com o código **`REQUEST_ID_CONFLICT`**. O identificador já está associado à compra de duas ações. A carteira mantém os **800 € e 2 ACME** do cenário anterior e o histórico contém uma única entrada com esse identificador.

Se fores demonstrar a sincronização de uma réplica que regressa, mantém a réplica 1 parada até criares uma nova compra. Se acabares a demonstração aqui, volta a iniciá-la.

```bash
docker compose start shard0-r1
```
