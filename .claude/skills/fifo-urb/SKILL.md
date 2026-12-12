---
name: fifo-urb
description: Especificação e algoritmo de FIFO Uniform Reliable Broadcast (FIFO-URB) em CAMP_n,t[-FC, t<n/2], como dado nas aulas de TFD. Usar ao implementar, alterar, testar, rever ou explicar o módulo de comunicação, os canais com retransmissão, a camada URB ou a camada FIFO do projeto, ou ao responder a perguntas sobre estes protocolos.
---

# FIFO-URB no projeto

Fonte: aulas de TFD (Bessani), `tfd-02-broadcast1.pdf` (URB, FIFO), `tfd-03-broadcast2.pdf`
(canais justos, URB com t < n/2) e o livro de Raynal (2018), caps. 2–3.

## Especificação (o que tem de ser verdade)

Cada mensagem tem identificador único ⟨`sender`, `seq_nb`⟩.

- **URB-validity:** se um processo entrega `m`, então `m` foi difundida por `m.sender`.
- **URB-integrity:** cada processo entrega `m` no máximo uma vez.
- **URB-termination-1:** se um processo não-faltoso difunde `m`, ele próprio entrega `m`.
- **URB-termination-2 (uniformidade):** se **algum** processo entrega `m` (mesmo um que
  falhe depois), todos os processos não-faltosos entregam `m`.
- **FIFO:** se um processo difunde `m` e depois `m'`, nenhum processo entrega `m'` sem ter
  entregue `m` antes. Não há restrições entre mensagens de emissores diferentes.

Validity e integrity são propriedades de *safety*; as de termination são de *liveness*.

## Modelo

CAMP_n,t[-FC, t < n/2]: processos assíncronos que falham por paragem, canais justos (podem
perder mensagens, mas uma mensagem reenviada infinitas vezes chega infinitas vezes).
No projeto: **n = 3 réplicas por shard, t = 1**.

Com t ≥ n/2 o URB é **impossível** com canais justos (argumento da partição em `tfd-03`).
Por isso um shard com só uma réplica não pode continuar a aceitar escritas.

## Algoritmo

> Os slides mostram o algoritmo como imagem. O pseudocódigo abaixo segue o livro de Raynal;
> confirmem os detalhes no slide 10 de `tfd-03-broadcast2.pdf` e no slide 16 de
> `tfd-02-broadcast1.pdf`.

### Camada URB (canais justos, t < n/2)

```
URB_broadcast(m):
    send MSG(m) to self

when MSG(m) received from p_k:
    if first reception of m:
        rec_by[m] ← {i, k}
        start task Diffuse(m)
    else:
        rec_by[m] ← rec_by[m] ∪ {k}
    send ACK(m) to p_k

when ACK(m) received from p_k:
    rec_by[m] ← rec_by[m] ∪ {k}

when |rec_by[m]| ≥ t + 1 and m not yet urb-delivered:
    URB_deliver(m)

task Diffuse(m):
    repeat forever:
        for each j ≠ i with j ∉ rec_by[m]:
            send MSG(m) to p_j
```

Ideias principais:
1. **Retransmissão:** constrói um canal fiável sobre o canal justo.
2. **Entregar só quando t + 1 processos receberam `m`:** pelo menos um deles é não-faltoso
   e garante que `m` chega aos restantes. É isto que dá a uniformidade.

### Adaptação no projeto (decisão do grupo, I18 e I22)

O projeto **não usa a regra t + 1**. Usa um detetor de falhas (o ZooKeeper) e entrega quando
**todas as réplicas não suspeitas** receberam `m`:

```
when rec_by[m] ⊇ (todas − suspeitas) and m not yet urb-delivered:
    URB_deliver(m)
```

- Quando o conjunto de suspeitas muda, o URB reavalia todas as mensagens à espera
  (`Urb.onSuspectedChange`), senão uma mensagem à espera de uma réplica que morreu nunca
  seria entregue.
- O `Diffuse` não envia para réplicas suspeitas.
- Esta regra só garante a uniformidade se uma réplica suspeita estiver mesmo fora do jogo.
  Como uma sessão do ZooKeeper pode expirar com a réplica viva, **uma réplica suspeita é
  tratada como falhada** (I22): as outras ignoram as suas mensagens do URB (MSG e ACK), e
  ela só volta a contar depois da reintegração (I16).
- Sem suspeitas, a entrega espera pelas três réplicas: se uma estiver em baixo e ainda não
  for suspeita, as escritas esperam (e podem dar 503 por timeout).

O algoritmo **não é quiescente** (a tarefa `Diffuse` não termina sozinha). Na prática,
param-se as retransmissões para `p_j` quando `j ∈ rec_by[m]`, ou quando o detetor de falhas
ou o ZooKeeper indicam que `p_j` saiu da configuração.

### Camada FIFO (sobre URB)

```
init: next[1..n] ← 1;  pending ← ∅;  my_seq ← 0

FIFO_broadcast(m):
    my_seq ← my_seq + 1
    URB_broadcast(⟨m, i, my_seq⟩)

when ⟨m, j, sn⟩ is urb-delivered:
    pending ← pending ∪ {⟨m, j, sn⟩}
    while ∃ ⟨m', j, sn'⟩ ∈ pending with sn' = next[j]:
        FIFO_deliver(m')
        remove it from pending
        next[j] ← next[j] + 1
```

## Porque é que FIFO chega neste projeto

Dentro de um shard só o primary difunde entradas do log. Com um único emissor, **a ordem
FIFO é a mesma em todas as réplicas**. Não é preciso ordem total, que nem sequer pode ser
implementada em CAMP_n,t (ver `tfd-02`, slide 25). O exemplo de pagamentos no fim de
`tfd-02` usa a mesma ideia.

Isto só se mantém se houver **um único primary válido por época** (ver I9–I11 em
`docs/invariants.md`). As mensagens levam a época, e o identificador passa a ser
⟨`epoch`, `sender`, `seq`⟩.

## Regras para o código

- Separar as camadas: canal (retransmissão + deduplicação) → URB → FIFO → replicação.
  Cada camada só usa a interface da camada de baixo.
- **Entregue não é o mesmo que persistido nem que confirmado.** A entrega FIFO passa a
  entrada à replicação; a persistência e a resposta ao cliente acontecem depois (ver a
  skill `durable-replication`).
- Deduplicar por identificador da mensagem, não pelo conteúdo.
- Um timeout não prova que um processo falhou: pode ser só um atraso.
- Não trocar o algoritmo por outro (Raft, Paxos, ZAB, Kafka, etc.).

## Ponto em aberto: réplicas que reiniciam

O algoritmo das aulas assume que um processo que falha não volta. No projeto as réplicas
reiniciam. O grupo tem de decidir (questão 2 em `docs/invariants.md`) entre:
- persistir `rec_by`, `next[]` e as entradas recebidas antes de enviar `ACK`; ou
- tratar a réplica reiniciada como nova: não participa no URB até fazer transferência de
  estado do primary atual (I16).

Não decidir isto sozinho.

## Testes a escrever

- Mensagens perdidas e duplicadas no canal: cada mensagem é entregue exatamente uma vez.
- Mensagens fora de ordem: a camada FIFO entrega pela ordem de `seq`.
- Primary falha depois de um backup receber `m`: o outro backup também acaba por entregar `m`.
- Primary falha antes de qualquer backup receber `m`: ninguém entrega `m`.
- Mensagem de uma época anterior chega atrasada: é rejeitada.

## Ao explicar

As regras da disciplina dizem que os alunos têm de saber explicar todo o trabalho. Quando
gerares ou alterares código deste módulo, explica em poucas linhas que propriedade cada
parte garante e porquê.
