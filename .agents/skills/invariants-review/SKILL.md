---
name: invariants-review
description: Revisão de código do projeto contra as invariantes de docs/invariants.md e o modelo de falhas das aulas de TFD. Usar quando pedirem para rever, verificar ou validar código, um diff ou um pull request, e antes de dar por terminada qualquer alteração à comunicação, FIFO-URB, replicação, failover, armazenamento, encaminhamento ou idempotência.
---

# Revisão contra as invariantes

Objetivo: encontrar execuções com falhas em que o código viola uma invariante. Código que
funciona sem falhas não chega.

## Passos

1. Lê `docs/invariants.md` e identifica as invariantes que a alteração toca.
2. Para cada uma, procura uma execução que a viole. Considera sempre:
   - o primary pára **antes**, **durante** e **depois** de cada passo (receber o pedido,
     difundir, um backup gravar, os dois gravarem, responder ao cliente);
   - mensagens perdidas, duplicadas, atrasadas ou fora de ordem;
   - uma mensagem de uma época anterior que chega depois da promoção;
   - o primary pausado ou isolado do ZooKeeper que volta a correr;
   - uma réplica que reinicia a meio;
   - o cliente que repete o pedido com o mesmo `requestId`;
   - dois pedidos concorrentes para a mesma conta.
3. Verifica os pontos que costumam falhar:
   - [ ] A resposta ao cliente só sai depois da persistência exigida (I1).
   - [ ] Operação, estado e resultado do `requestId` são gravados na mesma transação (I2, I6).
   - [ ] O código não trata "entregue" como "persistido" nem "persistido" como "confirmado".
   - [ ] Toda a mensagem de replicação leva a época e a época antiga é rejeitada (I10).
   - [ ] Antes de responder ou retomar, o primary confirma a liderança no ZooKeeper (I11).
   - [ ] Sem duas réplicas sincronizadas, o shard recusa escritas (I14).
   - [ ] Nada de estado partilhado entre shards que torne um dependente do outro (I15).
   - [ ] A disseminação continua a ser FIFO-URB, sem atalhos (I17, I18).
   - [ ] A deduplicação usa identificadores e não conteúdo (I19).
   - [ ] Os erros da API são os previstos (I20).
   - [ ] Os timeouts não são tratados como prova de falha.
4. Verifica se há testes para os cenários de falha relevantes. Se faltarem, propõe-nos.
5. Se encontrares algo que depende de uma questão em aberto, assinala-o em vez de escolher.

## Formato da resposta

Para cada problema:

```
[I<n>] <título curto>
Onde: <ficheiro:linha>
Execução que falha: <sequência concreta de passos e falhas>
Resultado: <o que fica errado, ex.: dois débitos para C42-001>
Sugestão: <correção mínima>
```

No fim, lista as invariantes verificadas sem problemas e os testes em falta. Se não
encontrares problemas, diz quais cenários percorreste. Não digas só "está correto".

Ordena por gravidade: perda de operações confirmadas e duplicação de débitos primeiro.

## Limites

Esta revisão não substitui a revisão de um colega. Não faças commit, push nem merge.
Para os detalhes dos protocolos, usa as skills `fifo-urb` e `durable-replication`.
