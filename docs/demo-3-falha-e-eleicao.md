# Demonstração 3 — Falha e eleição de outro primary

Faz primeiro a [demonstração 2](demo-2-compra-encaminhada.md). Usa dois terminais Bash abertos na pasta do projeto. Este guião assume que o primary inicial do shard 0 é a réplica 1 na época 1 e que as réplicas 2 e 3 estão em dia.

## Terminal 2 — Confirmar o estado antes da falha

```bash
docker compose exec zk2 zkCli.sh -server localhost:2181
```

No prompt do ZooKeeper, escreve **uma linha de cada vez** e carrega em Enter.

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
get /tfd/shards/0/leader-ready
get /tfd/shards/0/candidates/2
get /tfd/shards/0/candidates/3
```

Espera ver `[1, 2, 3]`, `1:1` e `1:true`. Nos candidatos 2 e 3, a primeira linha identifica a réplica. A sequência e os hashes nas linhas seguintes devem coincidir. Se o estado for diferente, confirma o estado do ensaio antes de parar qualquer réplica.

## Terminal 1 — Provocar a falha do primary

```bash
docker compose kill -s SIGKILL shard0-r1
sleep 15
docker compose ps -a
```

Mostra que `shard0-r1` ficou parado. Durante a espera, explica que o nó efémero do líder desaparece quando expira a sessão da réplica 1 no ZooKeeper. Os backups reparam na ausência do nó e comparam os logs.

## Terminal 2 — Confirmar a eleição

No mesmo prompt do ZooKeeper, executa estes comandos um de cada vez.

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
get /tfd/shards/0/epoch
get /tfd/shards/0/leader-ready
quit
```

Espera ver `[2, 3]`, `2:2`, `2` e `2:true`. Se a eleição ainda estiver a decorrer, repete as consultas antes de executar `quit`. Com logs iguais, a réplica 2 ganha por ter o menor identificador.

## Terminal 1 — Mostrar o registo da eleição

```bash
docker compose logs --since 5m shard0-r2 | grep 'eleita primary'
```

Procura a mensagem que indica que a réplica 2 foi eleita primary do shard 0 na época 2. Mantém a réplica 1 parada para demonstrar a compra preservada no novo primary. Quando terminares os passos que dependem da falha, volta a iniciá-la com `docker compose start shard0-r1`.
