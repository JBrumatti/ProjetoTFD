---
name: durable-replication
description: Durabilidade, persistência, log, checkpoints, transferência de estado, idempotência e failover primary-backup com épocas no projeto, com base na aula de Durable State Machine Replication de TFD e no relatório do projeto. Usar ao implementar, alterar, testar, rever ou explicar replicação, armazenamento, recuperação de réplicas, promoção de backups, épocas, ZooKeeper ou o tratamento de requestId.
---

# Replicação durável no projeto

Fonte: aula `tfd-07b-durability.pdf` (Bessani et al., *On the Efficiency of Durable State
Machine Replication*, USENIX ATC 2013) e o relatório do projeto (secção 4).

## A propriedade central

**Durabilidade:** qualquer pedido concluído no cliente aparece no estado do serviço depois
de uma recuperação.

Consequência direta, dita na aula: **a resposta ao cliente só pode ser enviada depois de a
operação estar executada e registada em armazenamento persistente.** Escrever no disco de
forma assíncrona é mais rápido, mas perde a durabilidade se as réplicas falharem.

No projeto isto é a invariante I1. O número de réplicas que têm de ter persistido antes da
resposta ainda está por decidir (questão 1 em `docs/invariants.md`). Não assumas uma resposta.

## Três acontecimentos distintos

| Acontecimento | Quem | Quando |
|---|---|---|
| Entregue | camada FIFO-URB | todas as réplicas não suspeitas receberam a entrada (I18) |
| Persistido | cada réplica | a operação e o resultado foram gravados numa transação local |
| Confirmado | primary → cliente | depois da persistência exigida pela regra de I1 |

## Persistência

- Usar um **log de escrita antecipada (WAL)**: acrescentar a entrada ao log, em sequência,
  antes de considerar a operação persistida. As escritas sequenciais são o que torna o WAL
  eficiente.
- A operação, o novo saldo/posições, o histórico e o **resultado associado ao `requestId`**
  são gravados **na mesma transação local** (I2). Se o resultado não for gravado com a
  operação, uma repetição depois do failover pode gerar um segundo débito (I6).
- A escrita tem de ser síncrona: chamar `fsync` ou equivalente, ou usar uma base de dados
  embutida com commits duráveis. Não confiar em buffers do sistema operativo.
- **Agrupar escritas em lotes** é a otimização indicada na aula (*parallel logging*):
  várias entradas num só `fsync`. Só vale a pena se o desempenho for um problema; não é
  um requisito.

## Checkpoints e tamanho do log

- Os checkpoints limitam o tamanho do log e o tempo de recuperação.
- Para o projeto, um log completo sem checkpoints é aceitável enquanto o estado for pequeno.
  Se forem implementados, o checkpoint fica com o número da última entrada incluída.
- *Fuzzy snapshots* exigem operações idempotentes. O ZooKeeper resolve isto forçando
  idempotência. No projeto, a idempotência por `requestId` já existe por causa do cliente.

## Transferência de estado

Uma réplica que recupera, ou que está atrasada, precisa de um estado atualizado: último
checkpoint + log a partir daí. Na aula, para falhas por paragem, basta pedir o estado à
réplica mais atualizada, sem validação.

No projeto, a sincronização acontece em três momentos:
1. o novo primary sincroniza a outra réplica antes de servir (I13);
2. uma réplica que volta sincroniza antes de participar como backup (I16);
3. o antigo primary volta como backup depois de sincronizar com o novo (I16).

Com n = 3, enquanto uma réplica está parada e outra transfere estado, o shard pode ficar
sem duas réplicas sincronizadas. Nesse caso o shard suspende as escritas (I14); não as aceita
só com uma réplica.

## Failover com épocas (do relatório)

1. A sessão do primary no ZooKeeper expira.
2. Os dois backups instalam a **nova época** e deixam de aceitar mensagens da anterior (I10).
3. Comparam os **logs persistidos**; ganha o mais completo e, em empate, o identificador
   mais baixo (I12). A promoção é registada no ZooKeeper, o que exige quórum (I9).
4. O novo primary envia ao outro backup as entradas que lhe faltam e só depois atende (I13).
5. O cliente repete com o mesmo `requestId` e recebe o resultado guardado, sem novo débito (I6).

Um primary que perde a ligação ao ZooKeeper suspende o atendimento. Antes de retomar ou de
responder a um pedido em curso, confirma no ZooKeeper que ainda é líder na mesma época (I11).
Voltar a ter ligação não chega para recuperar a liderança.

O ZooKeeper serve só para coordenação. Os dados das contas não passam por ele.

## Questões em aberto (não decidir sozinho)

Ver a secção "Questões em aberto" em `docs/invariants.md`. As mais ligadas a este módulo são:
- quantas réplicas persistem antes da confirmação ao cliente;
- como se numeram as entradas do log entre épocas;
- como se verifica a hipótese de que o log atrasado é um prefixo do outro.

## Testes a escrever

- Parar o primary **antes** de algum backup gravar: o saldo fica como estava e a repetição
  com o mesmo `requestId` é executada uma vez.
- Parar o primary **depois** de um só backup gravar: esse backup ganha a eleição, sincroniza
  o outro, e a repetição devolve o resultado guardado.
- Reiniciar uma réplica: recupera o estado do disco e sincroniza antes de voltar a participar.
- Antigo primary isolado do ZooKeeper: não confirma nada depois de a sessão expirar.
- `requestId` repetido com parâmetros diferentes: conflito, sem alterar o estado.

## Ao explicar

Os alunos têm de saber explicar todo o trabalho. Quando alterares este módulo, diz que
invariantes estão em jogo e em que ponto do código cada uma é garantida.
