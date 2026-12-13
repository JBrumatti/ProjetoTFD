# Demonstração 1 — Arranque e estado inicial

Usa dois terminais Bash abertos na pasta do projeto. Antes da apresentação, deixa o Docker a correr e desliga as ferramentas de IA.

## Terminal 1 — Docker e API

```bash
docker compose up -d --build
docker compose ps -a

for porta in 8001 8002 8003 8011 8012 8013; do
  echo "Porta $porta"
  curl -sS -i --max-time 5 "http://localhost:$porta/actuator/health"
  echo
done

curl -i http://localhost:8002/users/42/portfolio
```

O Compose deve mostrar seis réplicas Java e três servidores ZooKeeper. Cada API deve devolver HTTP 200 e `{"status":"UP"}`. Se alguma réplica ainda estiver a arrancar, volta a correr a verificação de saúde antes de continuar. Num ambiente limpo, a carteira da conta 42 mostra 1.000 € e zero ações.

## Terminal 2 — ZooKeeper

```bash
docker compose exec zk1 zkCli.sh -server localhost:2181
```

Quando aparecer o prompt `[zk: ... (CONNECTED)]`, escreve **uma linha de cada vez** e carrega em Enter.

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
get /tfd/shards/0/leader-ready
quit
```

Num arranque limpo, espera ver `[1, 2, 3]`, `1:1` e `1:true`. A primeira resposta lista as réplicas registadas. A segunda identifica a réplica 1 como primary na época 1. A terceira indica que a liderança da época 1 está pronta.

Se já ensaiaste neste ambiente, anota o primary e o saldo reais. Os volumes guardam o estado anterior e o comando de arranque reutiliza-o.

Segue para a [demonstração 2](demo-2-compra-encaminhada.md).
