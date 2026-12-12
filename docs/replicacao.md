# Replicação dentro de um shard

Como uma escrita passa do primary para os backups, como se detetam falhas e como se
trocam os líderes. As regras que isto tem de cumprir estão em [`invariants.md`](invariants.md);
aqui explica-se **como** o código as cumpre e porquê.

## 1. Camadas e caminho de uma escrita

```
TradingService ──► Fifo ──► Urb ──► ReliableTcpChannel ──► (rede) ──► outras réplicas
      ▲             │
      └── resposta ◄┘ commit no Ledger (SQLite)
```

| Classe | Faz |
|---|---|
| `TradingService` | Valida o pedido, calcula o resultado e espera pela replicação |
| `Fifo` | Dá o número de sequência e aplica as entradas pela ordem (I3, I4) |
| `Urb` | Garante que, se uma réplica entrega, todas as não suspeitas entregam (I18) |
| `ReliableTcpChannel` | Retransmite até ao ACK do canal e descarta duplicados (I19) |
| `Ledger` | Grava a operação numa transação local (I1, I2) |

Uma compra no primary:

1. `TradingService.execute` verifica que esta réplica é líder (I11) e calcula o resultado.
2. `Fifo.broadcast` dá-lhe o número `seq` e a época atual, e passa-a ao `Urb`.
3. O `Urb` envia `MSG` às outras réplicas. Cada uma responde com `ACK` e reencaminha a
   mensagem às restantes (`diffuse`).
4. Quando **todas as réplicas não suspeitas** a receberam, o `Urb` **entrega-a** ao `Fifo`.
5. O `Fifo` espera que a entrada anterior esteja aplicada e chama `Ledger.commit`: a
   operação fica **persistida** nesta réplica.
6. O `TradingService` volta a verificar a liderança e responde: a operação fica
   **confirmada**.

Nos backups acontecem os passos 3 a 5, sem o 6.

**Entregue, persistido e confirmado são coisas diferentes.** O ACK do URB quer dizer
"recebi", não "gravei". Por isso o primary só aceita escritas quando há pelo menos um backup
registado como vivo (`hasSynchronizedWriteQuorum`, questão 1 em `invariants.md`): esse backup
já recebeu a entrada quando o URB a entrega, e grava-a mesmo que o primary falhe a seguir.

### Variáveis do `Fifo`

| Variável | O que guarda |
|---|---|
| `next` | O número da próxima entrada a aplicar |
| `pending` | Entradas já entregues pelo URB, à espera da anterior |
| `mySeq` | O último número que esta réplica usou ao difundir |
| `epoch` | A época instalada |
| `waiting` | Os pedidos deste primary à espera de que a sua entrada seja aplicada |

## 2. Detetor de falhas

O detetor é o **ZooKeeper**. Cada réplica tem um nó efémero em `/tfd/replicas/{shardId}`, que
desaparece quando a sua sessão expira (10 s sem sinal).

- O ciclo de coordenação do `ZooKeeperReplicaDirectory` corre de 250 em 250 ms. Em cada ronda,
  lê os nós vivos e chama `ZooKeeperFailureDetector.update(vivos)`.
- O `update` calcula `suspeitos = pares − vivos`. Se mudou, guarda o novo conjunto e avisa o
  URB (`onSuspectedChange`), que reavalia as mensagens à espera.
- O `UrbFailureDetectorBinding` faz esta ligação detetor → URB. Fica numa classe à parte para
  não criar um ciclo de dependências entre os componentes do Spring.
- Sem ZooKeeper (testes, uma réplica só), usa-se o `NoSuspicionFailureDetector`, que nunca
  suspeita de ninguém.

### Suspeito = falhado (I22)

A regra "todas as não suspeitas receberam" só está certa se uma réplica suspeita estiver
mesmo fora do jogo. Mas uma sessão pode expirar com a réplica viva: uma pausa do garbage
collector, um `docker pause`, ou a rede cortada só para o ZooKeeper.

Não é possível saber se a réplica morreu. Então **decide-se que morreu**, e o sistema
garante que ela deixa de ter efeito, como se tivesse morrido:

1. **As outras ignoram-na.** O `Urb.receive` descarta as MSG e os ACK de uma réplica
   suspeita. Sem ACKs, ela nunca consegue entregar nem gravar uma escrita nova, mesmo que
   continue a correr e julgue ser líder. *(Feito.)*
2. **Ela pára.** Ao receber o `Expired` do ZooKeeper, o seu FIFO deixa de aplicar o que o
   URB lhe entrega. É uma rede de segurança: na prática, os outros já a suspeitam antes de ela
   saber. *(Por fazer.)*
3. **Só volta depois de recuperar.** Não se regista no ZooKeeper antes de se reintegrar (I16).
   Enquanto não se registar, continua suspeita e a regra 1 continua a aplicar-se.
   *(Feito: `rejoinIfCaughtUp` só cria o nó depois de o log chegar à sequência do líder.)*

Uma réplica que estava só lenta é tratada como uma que falhou e reiniciou: perde-se algum
tempo na reintegração, mas nunca se perde nem se troca uma escrita.

Porque é que a regra 3 é precisa: enquanto a réplica esteve suspeita, as outras aplicaram
entradas sem ela (por exemplo, 8, 9 e 10) e não lhas enviaram. Se ela voltasse a contar logo,
as entradas seguintes passariam a esperar pelo ACK dela, mas o seu FIFO ficaria parado à espera
da 8 para sempre. Contaria como viva sem ter os dados. Se as outras duas falhassem a seguir,
perdiam-se escritas confirmadas.

## 3. Épocas

A época é o **número do mandato** do líder. Sobe a cada eleição, através de um `multi` com
versões no ZooKeeper, por isso nunca há dois líderes com a mesma época (I9). Cada mensagem leva
a época de quem a enviou, e a chave de uma mensagem no URB é `(época, seq)`.

**Para que serve:** um líder antigo pode enviar mensagens sem saber que foi substituído. Pode ter
parado entre "verifiquei que sou líder" e "enviei", ou ter perdido a ligação ao ZooKeeper sem
receber ainda o `Expired`, ou a mensagem pode ter ficado atrasada na rede. Nenhuma verificação
feita pelo próprio líder evita isto. Quem o evita é **quem recebe**: um backup que já instalou a
época 2 rejeita as mensagens da época 1 (I10).

Sem épocas, o líder antigo e o novo podiam ambos enviar uma entrada 8, diferentes, e cada
backup ficaria com a que lhe chegasse primeiro: os logs divergiam.

**Como se instala:** em cada ronda do ciclo de 250 ms, o `ZooKeeperReplicaDirectory` lê o nó
`epoch` e publica-o no `EpochNotifier`. Este só avisa quando a época sobe. O `FifoEpochBinding`
liga-o a `Fifo.installEpoch`.

**O que faz o `installEpoch`:** o que da época antiga já foi aplicado, fica; o que ainda não
foi, deixa de existir.

| Limpeza | Sem ela |
|---|---|
| Tira do `pending` as entradas da época antiga | Uma entrada do líder antigo, calculada sobre um estado que já não existe, seria aplicada a seguir a uma entrada do líder novo, e a entrada verdadeira com esse número seria ignorada: os logs divergiam |
| `mySeq = next − 1` | Um antigo líder que voltasse a ser eleito ficaria à espera de difusões perdidas e daria 503 para sempre |
| Falha os pedidos do `waiting` com 503 | O cliente esperaria pelo timeout (10 s) por uma resposta que já se sabe ser "falhou" |

**O que as épocas não fazem:** não trazem dados. Uma réplica que ficou para trás não recupera
o que lhe falta por causa da época. Isso é a reintegração. A época diz *quem manda agora*; a
reintegração garante que *todos têm o mesmo*.

## 4. Threads e locks

### Threads

| Thread | Chama |
|---|---|
| HTTP (um pedido) | `TradingService.execute` → `Fifo.broadcast` → `Urb.broadcast` |
| Receção TCP do canal | `Urb.receive` → (entrega) → `Fifo.onUrbDeliver` → `Ledger.commit` |
| Ciclo de coordenação (250 ms) | `refreshEpoch` → `Fifo.installEpoch`; `update` do detetor → `Urb.onSuspectedChange` |
| Envio (uma thread virtual por mensagem) | `ReliableTcpChannel.send`, com retransmissão até ao ACK |

O URB **arranca** as threads de envio e não espera por elas: um envio para uma réplica em
baixo pode demorar muito, e não pode bloquear o resto.

### Locks

| Lock | Protege |
|---|---|
| `writeLock` do `TradingService` | Uma escrita de cada vez no primary (I3, I8) |
| `delivered` do canal | A deduplicação: cada mensagem é passada ao URB uma vez |
| `synchronized` do `EpochNotifier` | A época conhecida: só se avisa quando sobe |
| `synchronized` do `Urb` | O mapa `states` (`rec_by` e "já entregue") |
| `synchronized` do `Fifo` | `pending`, `next`, `mySeq` e `epoch` |

Ordem em que se pedem: `writeLock` → `delivered` → `EpochNotifier` → `Urb` → `Fifo` → `Ledger`.
Pedir sempre pela mesma ordem impede dois threads de ficarem à espera um do outro (deadlock).
Por isso, o `Fifo.broadcast` **liberta o seu lock antes** de chamar o `Urb`: caso contrário, o
pedido seria `Fifo` → `Urb`, ao contrário do caminho da entrega.

**Porque é que o URB precisa de lock:** três threads mexem no mapa `states` (HTTP, receção e o
ciclo de 250 ms). Sem o lock, a chegada do último ACK e uma mudança de suspeitas ao mesmo tempo
podiam ver as duas "pronta e ainda não entregue" e **entregar a mesma mensagem duas vezes**.
Com o lock, verificar, entregar e marcar como entregue acontecem juntos.

No detetor, o conjunto de suspeitos é `volatile` e é substituído por uma cópia imutável
(`Set.copyOf`) em vez de ser alterado: quem o lê, noutra thread, vê sempre um conjunto completo
e atual, sem precisar de lock.

## 5. Cenários de falha

| Cenário | O que acontece |
|---|---|
| O primary falha antes de alguém receber a entrada | Ninguém a tem. O cliente recebe 503 ou timeout e repete com o mesmo `requestId` no novo líder (I6) |
| O primary falha depois de um backup a receber | Esse backup reencaminhou-a ao outro (`diffuse`). Quando os dois suspeitam do primary, deixam de esperar por ele e entregam-na |
| O líder antigo acorda e continua um pedido a meio | Os backups suspeitam dele e não lhe fazem ACK (I22), e rejeitam a época antiga (I10). No líder antigo, o pedido falha com 503 pelo `installEpoch`, pela verificação da liderança ou pelo timeout (I11) |
| O líder tem todos os ACKs e pára antes de gravar | Os backups já tinham trocado as cópias e gravado a entrada antes da eleição: os três ficam com ela. O cliente recebe 503, repete e recebe o resultado guardado (I6). O caso raro em que os backups não a gravaram está em "Limitações aceites" em `invariants.md` |
| Uma réplica é suspeita e volta | Não se regista enquanto estiver atrasada: pede ao líder o que falta (`SYNC_REQUEST`/`SYNC_ENTRY`) e só depois cria o nó em `/tfd/replicas` (I16) |
| Os dois backups falham | O primary fica sem backups registados e recusa as escritas com 503, porque elas ficariam só nele (I1) |

### Proteções contra o líder antigo

| Onde | Mecanismo | Impede |
|---|---|---|
| Líder antigo, início do pedido | `assertLocalLeadership` | Pedidos novos |
| Líder antigo, pedido a meio | `installEpoch` | Que o pedido fique pendurado |
| Líder antigo, antes de responder | `assertLocalLeadership` | Confirmar uma escrita que não vale (I11) |
| Backups | Filtro de suspeitos no `Urb.receive` | Que o líder antigo junte ACKs e grave sozinho (I22) |
| Backups | Época na mensagem | Aplicar uma escrita do líder antigo (I10) |

## 6. O que falta

1. **Reintegração: comparar o conteúdo dos logs (I4, I16).** Já funciona: a réplica que volta
   pede ao líder o que lhe falta (`SYNC_REQUEST`/`SYNC_ENTRY`, pelo mesmo canal TCP; o
   `SYNC_REQUEST` passa à frente do filtro de suspeitos), as entradas entram no `pending` do
   FIFO e a réplica só se regista quando chega à sequência do líder. Falta:
   - comparar os **hashes** do log com os do líder (`ReplicaProgress.isPrefixOf`, como na
     eleição), e não só o `lastSequence`. Hoje, uma réplica com uma entrada diferente (ver
     "Limitações aceites" em `invariants.md`) volta sem ninguém dar por isso. O ponto está
     marcado com um comentário em `StateTransfer.catchUp`. Falta o grupo decidir se a réplica
     pára com erro ou se apaga a base de dados e copia tudo;
   - limitar a frequência dos `SYNC_REQUEST`: hoje a réplica atrasada pede em cada ronda
     (250 ms) e o líder reenvia toda a cauda do log de cada vez;
   - aceitar `SYNC_ENTRY` só do líder atual.
2. **Pausa do FIFO no `Expired` (I22, regra 2).** Ao receber o `Expired`, o FIFO devia deixar
   de aplicar entradas até ao fim da reintegração.
3. **Limpeza do mapa `states` do `Urb`.** As entradas nunca são removidas, por isso a memória
   cresce com cada escrita.
4. **Testes.** Falta um teste para o filtro de suspeitos no `Urb.receive`. O
   `ZooKeeperReplicaDirectory` (eleição, `markReadyIfBackupsCaughtUp`, `rejoinIfCaughtUp`) não
   tem testes, e não há testes com um ZooKeeper real. Os cenários de demonstração de
   `invariants.md` ainda não foram verificados no Compose.
