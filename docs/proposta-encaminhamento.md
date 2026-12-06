# Proposta: encaminhamento sem ponto único de falha

Estado: **por decidir pelo grupo** (ver a questão em aberto 5 em `invariants.md`).

Texto para acrescentar à secção 3 do relatório ("Arquitetura dos dois shards"), a seguir ao
parágrafo sobre o encaminhamento.

Figura 1 atualizada: [`figuras/figura1-encaminhamento.png`](figuras/figura1-encaminhamento.png)
(fonte em `figuras/figura1-encaminhamento.svg`, gerada por `figuras/gerar_figura1.py`).
Legenda sugerida: *Figura 1. Encaminhamento Active-Active em todas as réplicas e replicação
dentro de cada shard.*

---

## Texto para o relatório

**Encaminhamento sem ponto único de falha.** O encaminhamento não corre num processo
próprio. Cada uma das seis réplicas expõe a API REST e serve de ponto de entrada: ao
receber um pedido, calcula o shard da conta, consulta o ZooKeeper para localizar o
respetivo primary e reencaminha-lhe o pedido. Todas as réplicas atendem pedidos ao mesmo
tempo (Active-Active). O cliente conhece a lista de endereços e, se um não responder,
repete o pedido noutro, com o mesmo `requestId`.

Esta solução é possível porque o encaminhamento não guarda estado. O saldo, as posições, o
histórico e os resultados por `requestId` ficam nas réplicas do shard, e a localização do
primary vem do ZooKeeper. Por isso, a correção não depende de qual réplica recebe o pedido.
Se uma réplica tiver uma visão desatualizada da liderança e enviar o pedido ao antigo
primary, este recusa-o, porque já não é líder na época atual, e o cliente repete o pedido.
Se a réplica que recebeu o pedido falhar antes de responder, o cliente repete-o noutra, e
o `requestId` garante que a operação produz no máximo um efeito.

Pusemos de parte uma configuração Active-Passive, com uma instância de encaminhamento ativa
e outra de reserva. Como não há estado a transferir entre elas, a reserva só acrescentaria
uma eleição e um tempo de failover. Também não usamos um balanceador de carga à frente das
réplicas, porque passaria a ser ele o ponto único de falha.

Tal como nas réplicas, um timeout no encaminhamento não prova que o primary falhou. O
encaminhamento não marca réplicas como falhadas nem provoca mudanças de líder: essa decisão
pertence ao ZooKeeper, através da expiração das sessões.

---

## Cenário a acrescentar à tabela de demonstrações

| Cenário | Passos | Invariantes |
|---|---|---|
| Falha do ponto de entrada | Enviar uma compra através de uma réplica e pará-la antes da resposta; repetir noutra com o mesmo `requestId`; verificar que a compra só tem efeito uma vez e que as contas dos dois shards continuam acessíveis | I6, I15, I21 |

## Implementação (branch `feat/encaminhamento-replicas`)

- `pt.tfd.routing.RequestRouter` decide se o pedido é atendido aqui (esta réplica é o
  primary do shard da conta) ou reencaminhado. Os backups reencaminham também as contas do
  seu shard, incluindo as leituras.
- `pt.tfd.routing.RequestForwarder` reencaminha o pedido com o mesmo corpo, incluindo o
  `requestId`, e devolve ao cliente a resposta do primary sem a alterar: estado, corpo,
  `Content-Type` e `Retry-After` (I6, I20). Se o primary não responder (ligação recusada ou
  timeout de 5 s), devolve 503 `SHARD_UNAVAILABLE`, sem marcar nenhuma réplica como falhada.
  Não repete pedidos por si: quem repete é o cliente.
- **No máximo um salto:** o pedido reencaminhado leva o cabeçalho `X-TFD-Forwarded`. Uma
  réplica que o receba sem ser o primary, na sua visão, recusa-o com 503 em vez de o
  reencaminhar outra vez. Assim, duas réplicas com visões diferentes da liderança não criam
  um ciclo.
- **Provisório:** o primary de cada shard é fixo na configuração (`PRIMARIES` no
  `docker-compose.yml`, `pt.tfd.routing.StaticPrimaryResolver`). Quando existir a
  coordenação, entra uma implementação de `PrimaryResolver` que lê a liderança do ZooKeeper.
  O cabeçalho `X-TFD-Forwarded` não dá autoridade nenhuma: o primary continua a ter de
  verificar a sua própria liderança e época (I11).
- O cliente com a lista de endereços ainda não está implementado.
