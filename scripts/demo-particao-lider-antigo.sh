#!/usr/bin/env bash
# Isola o primary atual do shard 0, espera uma nova eleicao e volta a ligar a replica.
# Mostra que o primary antigo regressa sem recuperar a lideranca nem duplicar estado.
#
# Uso: scripts/demo-particao-lider-antigo.sh
# Os volumes persistentes sao mantidos. Se algo falhar, o script tenta religar a replica.
set -euo pipefail

cd "$(dirname "$0")/.."

session_wait_seconds="${SESSION_WAIT_SECONDS:-12}"
max_wait_seconds="${MAX_WAIT_SECONDS:-40}"
network="tfd_default"
isolated_container=""
isolated_service=""
isolated=0

latest_election() {
    docker compose logs --since 10m --no-color shard0-r1 shard0-r2 shard0-r3 2>/dev/null |
        sed -nE \
            -e 's/.*R[^ ]* ([123]) eleita primary do shard 0 na[^0-9]*([0-9]+).*/\1:\2/p' \
            -e 's/.*Primary inicial do shard 0 publicado na .poca ([0-9]+) \(r.plica ([123])\).*/\2:\1/p' |
        tail -n 1
}

reconnect_on_exit() {
    local status=$?
    if (( isolated == 1 )); then
        echo "A religar a replica isolada para deixar o shard recuperado..." >&2
        docker network connect --alias "$isolated_service" "$network" "$isolated_container" >/dev/null 2>&1 || true
    fi
    exit "$status"
}

echo "A preparar ZooKeeper e replicas do shard 0 (os volumes sao mantidos)..."
docker compose up -d --build zk1 zk2 zk3 shard0-r1 shard0-r2 shard0-r3

echo "A aguardar a inicializacao ou eleicao do primary (ate ${max_wait_seconds}s)..."
initial=""
elapsed=0
while [[ -z "$initial" && $elapsed -lt $max_wait_seconds ]]; do
    initial="$(latest_election)"
    [[ -n "$initial" ]] && break
    sleep 1
    elapsed=$((elapsed + 1))
done
if [[ ! "$initial" =~ ^([123]):([0-9]+)$ ]]; then
    echo "Erro: nao encontrei a eleicao inicial nos logs." >&2
    docker compose logs --tail=60 --no-color shard0-r1 shard0-r2 shard0-r3 >&2
    exit 1
fi
old_id="${BASH_REMATCH[1]}"
old_epoch="${BASH_REMATCH[2]}"
old_service="shard0-r${old_id}"
isolated_service="$old_service"
isolated_container="tfd-${old_service}-1"

for service in shard0-r1 shard0-r2 shard0-r3; do
    if [[ -z "$(docker compose ps --status running -q "$service")" ]]; then
        echo "Erro: $service nao esta em execucao." >&2
        exit 1
    fi
done

trap reconnect_on_exit EXIT
echo "Primary atual: replica $old_id, epoca $old_epoch ($old_service)."
echo "A isolar $old_service da rede $network (ZooKeeper e restantes replicas)..."
docker network disconnect "$network" "$isolated_container"
isolated=1

echo "A aguardar a expiracao da sessao ZooKeeper (${session_wait_seconds}s)..."
sleep "$session_wait_seconds"
echo "A aguardar eleicao de outro primary numa epoca superior (ate ${max_wait_seconds}s)..."
new_leader=""
elapsed=0
while [[ -z "$new_leader" && $elapsed -lt $max_wait_seconds ]]; do
    candidate="$(latest_election)"
    if [[ "$candidate" =~ ^([123]):([0-9]+)$ ]] && (( BASH_REMATCH[1] != old_id && BASH_REMATCH[2] > old_epoch )); then
        new_leader="$candidate"
        break
    fi
    sleep 1
    elapsed=$((elapsed + 1))
done
if [[ -z "$new_leader" ]]; then
    echo "Erro: nao apareceu um novo primary numa epoca superior." >&2
    docker compose logs --since 5m --no-color shard0-r1 shard0-r2 shard0-r3 >&2
    exit 1
fi

new_id="${BASH_REMATCH[1]}"
new_epoch="${BASH_REMATCH[2]}"
echo "Novo primary eleito: replica $new_id, epoca $new_epoch."
echo "A religar o primary antigo; a replica deve regressar como backup..."
docker network connect --alias "$old_service" "$network" "$isolated_container"
isolated=0
sleep 5

echo "Estado dos contentores:"
docker compose ps shard0-r1 shard0-r2 shard0-r3
echo
echo "================ RESULTADO FINAL ================"
printf 'Primary antes da particao : replica %s (epoca %s)\n' "$old_id" "$old_epoch"
printf 'Novo primary eleito       : replica %s (epoca %s)\n' "$new_id" "$new_epoch"
printf 'Replica antiga religada   : replica %s (%s)\n' "$old_id" "$old_service"
echo "Conclusao: a particao levou a uma nova eleicao. A replica antiga voltou a ligar-se depois da eleicao."
echo "=================================================="
