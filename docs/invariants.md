# Invariantes

Propriedades que o sistema tem de garantir sempre, incluindo durante falhas.
Derivadas do relatório da 1.ª entrega e da aula de durabilidade (`tfd-07b-durability.pdf`). Qualquer alteração que as afete tem de
indicar o identificador (`I1`, `I2`, …) e ter um teste que a verifique.

Modelo de falhas: cada shard tolera a paragem e o reinício de **uma** réplica de
cada vez (n = 3, t = 1). A comunicação pode ter atrasos e interrupções transitórias.

**Detetor de falhas — decidido pelo grupo.** O detetor é o ZooKeeper: uma réplica é
suspeita quando o seu nó efémero em `/tfd/replicas/{shardId}` desaparece, isto é, quando a
sua sessão expira. Uma sessão pode expirar com a réplica viva (pausa do garbage collector,
`docker pause`, rede cortada só para o ZooKeeper): um timeout não prova uma falha. Por isso,
**uma réplica suspeita é tratada como falhada** (I22). O sistema não consegue saber se ela
morreu, então garante que, para os outros, ela deixa de ter efeito, como se tivesse morrido:

- as outras réplicas deixam de contar com ela (a regra de entrega do URB não espera por ela,
  I18) e ignoram tudo o que ela envia pelo URB, incluindo os ACKs;
- sem os ACKs das outras, ela não consegue entregar nem gravar escritas novas, mesmo que
  continue a correr e julgue ser líder;
- ela só volta a contar como viva depois de se reintegrar (I16): até lá não se regista
  no ZooKeeper e continua suspeita.

Assim, a suspeita nunca está "errada": uma réplica que estava só lenta passa a estar
falhada para todos os efeitos, e recupera como uma réplica que reiniciou. O custo é ter de
se reintegrar; o ganho é que a regra "todos os não suspeitos receberam" fica correta.

## Três acontecimentos que não se podem confundir

| Acontecimento | Significado |
|---|---|
| **Entregue** | A camada FIFO-URB entregou a entrada do log à replicação |
| **Persistido** | A réplica gravou a operação e o resultado numa transação local, com escrita síncrona em disco |
| **Confirmado** | O cliente recebeu a resposta de sucesso |

Uma operação pode estar entregue e ainda não persistida, ou persistida e ainda não
confirmada. O código nunca deve tratar uma destas situações como se fosse a outra.

## Durabilidade e estado

- **I1 — Uma operação confirmada nunca desaparece.** Depois de o cliente receber a
  confirmação, a operação sobrevive à falha do primary e à promoção de um backup.
  É a propriedade de durabilidade da aula: qualquer pedido concluído no cliente aparece
  no estado do serviço depois de uma recuperação. Para a garantir:
  - a resposta ao cliente só é enviada depois de a operação estar **executada e gravada**
    em armazenamento persistente;
  - a gravação é **síncrona** (`fsync` ou commit durável). Uma escrita assíncrona, ainda
    em buffer, não conta como persistida, porque se perde se a réplica falhar;
  - a operação tem de estar persistida em réplicas suficientes para sobreviver à falha do
    primary (ver a questão 1). O primary só aceita escritas quando há pelo menos um backup
    registado como vivo (`hasSynchronizedWriteQuorum`).
- **I2 — Atomicidade dentro do shard.** O saldo, as posições, o histórico e o
  resultado associado ao `requestId` são atualizados juntos, numa única transação local.
- **I3 — Escritas em série.** Dentro de um shard, as escritas são processadas por
  ordem, uma de cada vez, cada uma com um número de sequência.
- **I4 — Mesma ordem em todas as réplicas.** Todas as réplicas aplicam as entradas do
  log pela mesma ordem (a ordem FIFO do primary).
- **I5 — Saldo e posições nunca negativos.** Uma compra sem saldo suficiente ou uma
  venda sem ações suficientes é rejeitada.

## Idempotência

- **I6 — No máximo um efeito por `requestId`.** O mesmo `requestId` numa conta nunca
  produz dois débitos ou dois créditos. Uma repetição devolve o resultado guardado,
  também depois de um failover.
- **I7 — Conflito de `requestId`.** Reutilizar um `requestId` já registado com
  parâmetros diferentes devolve um erro de conflito e não altera o estado.
- **I8 — Concorrência.** De duas compras simultâneas cujo custo total excede o saldo,
  apenas uma é confirmada.

## Liderança e épocas

- **I9 — Um único primary válido por shard e por época.** A promoção é formalizada
  através do ZooKeeper e exige contactar um quórum do ZooKeeper.
- **I10 — Mensagens de épocas antigas são rejeitadas.** Cada mensagem de replicação
  leva a época em que foi enviada. Uma réplica que já instalou a época `e` rejeita
  mensagens de épocas anteriores, mesmo que o antigo primary ainda esteja em execução.
  Ao instalar a época nova, a camada FIFO descarta as mensagens da época anterior que ainda
  não foram aplicadas (o que já foi aplicado fica) e os pedidos do líder antigo que esperavam
  pela replicação falham com 503. A época é lida do ZooKeeper em cada ronda do ciclo de
  coordenação (250 ms).
- **I11 — Um líder antigo não confirma escritas.** O primary suspende o atendimento
  quando perde a ligação ao ZooKeeper. Antes de retomar ou de responder a um pedido
  que ficou em curso, verifica no ZooKeeper que ainda é líder e que a sua época continua
  ativa. Se a verificação falhar ou o ZooKeeper estiver inacessível, continua suspenso.
  Restabelecer a ligação, por si só, não recupera a liderança. A liderança é verificada
  no início de cada escrita e outra vez depois da replicação, antes de responder: um
  processo pode parar entre a verificação e o envio, por isso a primeira verificação
  sozinha não chega.
- **I12 — Escolha do novo primary.** Após a expiração da sessão do primary, os backups
  instalam a nova época, comparam os logs persistidos e é escolhido o backup com o log
  mais completo. Em caso de empate, ganha o identificador mais baixo.
- **I13 — Sincronizar antes de servir.** O novo primary só atende pedidos depois de
  sincronizar o log com a outra réplica disponível.

## Disponibilidade e recuperação

- **I14 — Escritas só com duas réplicas sincronizadas.** Um shard só aceita escritas
  com um primary válido e duas réplicas sincronizadas. Caso contrário, suspende o
  atendimento e devolve um erro de indisponibilidade temporária.
- **I15 — Isolamento entre shards.** A falha ou recuperação de um shard não impede o
  funcionamento do outro.
- **I16 — Reintegração.** Uma réplica que volta (incluindo o antigo primary) só
  participa como backup depois de sincronizar o estado com o primary atual.
- **I22 — Uma réplica suspeita é tratada como falhada.** As outras réplicas ignoram as
  mensagens do URB (MSG e ACK) de uma réplica que suspeitam; só o pedido de sincronização
  da reintegração passa. A réplica não volta a registar-se no ZooKeeper antes de concluir
  a reintegração (I16). É esta invariante que torna correta a regra de entrega de I18.

## Protocolo

- **I17 — FIFO-URB é obrigatório.** As entradas do log são disseminadas com o
  algoritmo de Uniform Reliable Broadcast estudado nas aulas, com a regra de entrega
  adaptada ao detetor de falhas (I18), e com ordem FIFO por emissor. Não é substituído
  por outro protocolo.
- **I18 — Regra de entrega do URB — alterada pelo grupo.** A entrada só é entregue
  quando **todas as réplicas não suspeitas** a receberam (`rec_by ⊇ réplicas − suspeitas`).
  Quando o conjunto de suspeitas muda, as mensagens à espera são reavaliadas. A regra das
  aulas (t + 1, maioria) foi abandonada; esta só é correta porque uma réplica suspeita é
  tratada como falhada (I22). A camada FIFO espera pelas entradas anteriores do mesmo
  emissor antes de entregar.
- **I19 — Canais fiáveis.** Os canais ponto a ponto retransmitem mensagens perdidas e
  descartam duplicados.

## API

- **I20 — Erros distintos.** A API distingue: conta inexistente, símbolo ou quantidade
  inválidos, saldo ou posição insuficientes, shard temporariamente indisponível e
  conflito de `requestId`.
  Um 503 não diz se a operação teve efeito (pode ter sido um timeout): o cliente repete-a
  sempre com o mesmo `requestId` (questão 5).

## Cenários de demonstração

| Cenário | Passos | Invariantes |
|---|---|---|
| Compra e concorrência | Uma compra normal; duas compras simultâneas cujo total excede o saldo | I2, I5, I8 |
| Falha antes da replicação | Parar o primary antes de algum backup gravar; consultar a carteira; repetir com o mesmo `requestId` | I6, I12, I13 |
| Falha depois da replicação | Parar o primary depois de um backup gravar (ex.: entrada 7 só no backup 1); consultar; repetir com o mesmo `requestId` | I1, I6, I12, I13 |
| Líder antigo | Isolar o primary do ZooKeeper até a sessão expirar; verificar que as mensagens da época antiga são rejeitadas | I10, I11 |
| Recuperação e isolamento | Enquanto o shard 0 recupera, ler e escrever numa conta do shard 1; reintegrar a réplica e confirmar que as novas compras voltam a ser replicadas | I14, I15, I16 |

## Questões em aberto (decidir em grupo)

Os agentes não devem decidir estes pontos sozinhos.

1. **Quando é que o primary confirma ao cliente? — decidido pelo grupo.**
   - **Da aula:** a resposta só sai depois de a operação estar executada e gravada de forma
     síncrona em disco (ver I1).
   - **Porque gravar só no primary não chega:** no failover, o novo primary sai dos dois
     backups e só se comparam os logs dos backups (I12). Se só o primary tiver a operação e
     falhar a seguir, ela perde-se.
   - **Decisão:** o primary só aceita uma escrita se houver **pelo menos um backup registado
     como vivo** em `/tfd/replicas/{shard}` (`hasSynchronizedWriteQuorum`). Um backup só se
     regista depois de estar em dia (I16) e, a partir daí, recebe todas as entradas pelo URB.
     Como o URB só entrega quando todas as réplicas não suspeitas receberam (I18), quando o
     primary responde esse backup já tem a entrada e acaba por gravá-la, mesmo que o primary
     falhe a seguir. Para se perder, teriam de falhar também todos os backups antes de
     gravar, o que fica fora do modelo de falhas.
   - **Porque não basta o `leader-ready` (I13):** só diz que os backups estavam em dia no
     início da época, e nunca volta a `false`. Se os dois backups falharem depois, o primary
     ficaria sozinho a aceitar escritas.
   - **Verifica-se antes e depois da replicação** (`assertLocalLeadership` no
     `TradingService`). Se um backup ficar suspeito a meio, a entrega pode acontecer só com
     o primary, mas nessa altura o nó do backup já desapareceu do ZooKeeper (suspeito = nó
     apagado). A segunda verificação vê zero backups e responde 503, por isso o cliente
     nunca recebe sucesso por uma escrita que só o primary tem.
2. **Falhas com reinício vs. URB.** O URB das aulas assume que os processos falham e
   não voltam. Como as réplicas podem reiniciar, é preciso definir o que cada réplica
   grava em disco antes de reconhecer uma mensagem e o que recupera ao reiniciar.
3. **Números de sequência entre épocas — decidido pelo grupo.** A sequência continua
   globalmente por shard; a época é um campo separado da liderança. Assim, a entrada 7
   continua a ser a entrada 7 depois de uma mudança de época.
4. **Hipótese do prefixo — decidido pelo grupo.** Cada candidato publica no ZooKeeper a
   sequência e hashes SHA-256 cumulativos das entradas, sem publicar os dados das contas.
   Comparam-se os hashes na sequência do log mais curto. Se coincidirem, esse log é prefixo
   do mais longo; vence o mais completo e, em empate, o identificador mais baixo. Se não
   coincidirem, ou o resumo exceder o limite seguro do ZooKeeper, não há eleição. Um primary
   eleito com o log mais longo não serve pedidos até o backup atrasado estar sincronizado (I13).
5. **Onde corre o encaminhamento e como deixa de ser ponto único de falha?** O relatório
   diz que "a API encaminha o pedido para o primary", mas não diz onde corre o
   encaminhamento nem quantas instâncias há. Se houver uma única instância, é um ponto
   único de falha: se parar, nenhum shard é acessível, embora as réplicas estejam bem.
   - **Proposta: Active-Active, com cada réplica como ponto de entrada.** Já implementada na
     `main`, com o primary lido do ZooKeeper (ver `docs/proposta-encaminhamento.md`).
     Qualquer réplica aceita o pedido, calcula `shardId = userId mod 2`, consulta o
     ZooKeeper e reencaminha-o para o primary desse shard (deixa de recusar com
     `WrongShardException`). O cliente conhece a lista de endereços e, se um não
     responder, repete o pedido noutro com o mesmo `requestId`.
   - **Porque não Active-Passive:** o encaminhamento não guarda estado, por isso não há
     nada a passar da instância ativa para a passiva. Active-Passive só acrescentaria uma
     eleição e um tempo de failover, sem ganho.
   - **Porque não um balanceador à frente (ex.: nginx):** passaria a ser ele o ponto
     único de falha, a menos que o cliente também tenha uma lista de endereços.
   - **Invariante proposta:**
     **I21 — O encaminhamento não guarda estado nem decide a correção.** Pode haver
     várias instâncias com visões diferentes, ou desatualizadas, de quem é o primary. Um
     pedido enviado ao primary antigo é recusado por este (I9, I10, I11) e o cliente
     repete-o. Uma instância que falhe a meio de um pedido não deixa efeito duplicado,
     porque a repetição com o mesmo `requestId` devolve o resultado guardado (I6). Um
     timeout ou um 503 no encaminhamento não prova que o primary falhou: o encaminhamento
     não marca réplicas como falhadas nem provoca mudanças de líder.
   - **Timeout do primary (I20) — decidido pelo grupo.** Quando o primary não responde a
     tempo, ou a replicação excede o timeout, a resposta é `503 SHARD_UNAVAILABLE`, igual ao 503
     de um pedido que de certeza não teve efeito, embora a operação possa ter sido executada
     depois do timeout. **Decisão:** manter o 503 e fixar no contrato do cliente que um 503 se
     repete sempre com o mesmo `requestId`. A repetição é segura nos dois casos: se a operação
     não foi executada, é executada agora; se foi, devolve o resultado guardado (I6). Um código
     próprio para "resultado desconhecido" (504 ou `PRIMARY_TIMEOUT`) foi rejeitado porque não
     mudaria o que o cliente deve fazer.
   - **Cenário de demonstração proposto:** enviar uma compra através de uma réplica,
     parar essa réplica antes da resposta, repetir o pedido noutra com o mesmo
     `requestId` e verificar que a compra só tem efeito uma vez (I6, I21). Parar uma
     réplica de entrada do shard 0 e verificar que as contas dos dois shards continuam
     acessíveis pelas restantes (I15, I21).

## Limitações aceites

Casos conhecidos que o grupo decidiu não tratar, por serem muito improváveis.

1. **O líder antigo grava uma entrada que os backups rejeitam.** O primary P1 já tem os
   ACKs de todos para a entrada `s`, mas para (pausa, `docker pause`) mesmo antes de a
   entregar. A sessão expira e é eleito outro primary. Ao mesmo tempo, as cópias de `s`
   trocadas entre os dois backups atrasam-se mais do que o timeout da sessão, por isso
   nenhum backup a aplicou antes de instalar a época nova, e passam a rejeitá-la (I10).
   Quando P1 continua, o seu FIFO ainda não leu a época nova e grava `s`.
   - **Continua garantido:** o cliente não recebe sucesso (a verificação depois da
     replicação falha, I11) e os backups têm logs iguais entre si.
   - **Fica errado:** só o log de P1, que está excluído (I22). A reintegração compara os
     hashes dos logs publicados nos nós `candidates` e não deixa P1 voltar com a entrada
     diferente (I16): P1 fica de fora, com um erro no log, até alguém apagar o seu volume e
     o reiniciar.
   - No caso normal, os backups trocam as cópias em milissegundos e aplicam `s` antes da
     eleição: os três ficam com a mesma entrada, e a repetição do pedido devolve o
     resultado guardado (I6).
