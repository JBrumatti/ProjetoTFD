#!/usr/bin/env bash
# Demonstra o failover do shard 0 com uma pausa visivel sem primary.
#
# Uso: scripts/demo-eleicao-visivel.sh [shard0-r1|shard0-r2|shard0-r3]
# Se nao for indicado, identifica o primary pela mensagem de eleicao nos logs.
# Os volumes persistentes nao sao apagados.
set -euo pipefail

cd "$(dirname "$0")/.."

if [[ $# -gt 1 ]]; then
    echo "Uso: $0 [shard0-r1|shard0-r2|shard0-r3]" >&2
    exit 2
fi

requested_primary="${1:-}"
leaderless_seconds="${LEADERLESS_SECONDS:-8}"
session_wait_seconds="${SESSION_WAIT_SECONDS:-12}"
max_wait_seconds="${MAX_WAIT_SECONDS:-35}"
backups_stopped=0

latest_election() {
    docker compose logs --since 10m --no-color shard0-r1 shard0-r2 shard0-r3 2>/dev/null |
        sed -nE '
            s/.*Primary inicial do shard 0 publicado na época ([0-9]+) \(réplica ([123])\).*/\2:\1/p
            s/.*Réplica ([123]) eleita primary do shard 0 na época ([0-9]+).*/\1:\2/p
        ' |
        sort -t: -k2,2n | tail -n 1
}

all_replicas_running() {
    local service
    for service in shard0-r1 shard0-r2 shard0-r3; do
        if [[ -z "$(docker compose ps --status running -q "$service")" ]]; then
            echo "Erro: $service nao esta em execucao." >&2
            return 1
        fi
    done
}

recover_backups_on_error() {
    local status=$?
    if (( status != 0 && backups_stopped == 1 )); then
        echo >&2
        echo "O ensaio terminou com erro; a arrancar as duas backups para recuperar o shard..." >&2
        docker compose start "${backups[@]}" >/dev/null || true
    fi
    exit "$status"
}

echo "A preparar ZooKeeper e replicas do shard 0 (os volumes sao mantidos)..."
docker compose up -d --build zk1 zk2 zk3 shard0-r1 shard0-r2 shard0-r3

echo "A aguardar a identificacao do primary atual (ate ${max_wait_seconds}s)..."
observed_leader=""
elapsed=0
while [[ -z "$observed_leader" && $elapsed -lt $max_wait_seconds ]]; do
    observed_leader="$(latest_election)"
    [[ -n "$observed_leader" ]] && break
    sleep 1
    elapsed=$((elapsed + 1))
done

if [[ ! "$observed_leader" =~ ^([123]):([0-9]+)$ ]]; then
    echo "Erro: nao encontrei a publicacao inicial nem uma eleicao nos logs ao fim de ${max_wait_seconds}s." >&2
    docker compose ps -a zk1 zk2 zk3 shard0-r1 shard0-r2 shard0-r3 >&2
    docker compose logs --tail=60 --no-color shard0-r1 shard0-r2 shard0-r3 >&2
    exit 1
fi
primary_id="${BASH_REMATCH[1]}"
initial_epoch="${BASH_REMATCH[2]}"

case "$primary_id" in
    1) detected_primary=shard0-r1; backups=(shard0-r2 shard0-r3) ;;
    2) detected_primary=shard0-r2; backups=(shard0-r1 shard0-r3) ;;
    3) detected_primary=shard0-r3; backups=(shard0-r1 shard0-r2) ;;
esac

if [[ -n "$requested_primary" ]]; then
    case "$requested_primary" in
        shard0-r1) requested_id=1 ;;
        shard0-r2) requested_id=2 ;;
        shard0-r3) requested_id=3 ;;
        *) echo "Servico invalido: $requested_primary" >&2; exit 2 ;;
    esac
    if [[ "$requested_id" != "$primary_id" ]]; then
        echo "Erro: os logs indicam $detected_primary (epoca $initial_epoch), nao $requested_primary." >&2
        exit 1
    fi
fi
primary="${requested_primary:-$detected_primary}"

all_replicas_running
trap recover_backups_on_error EXIT

echo "Primary atual: replica $primary_id, epoca $initial_epoch ($primary)."
echo "A parar as duas backups para criar uma janela visivel sem primary..."
docker compose stop "${backups[@]}"
backups_stopped=1

echo "A matar abruptamente o primary $primary..."
docker compose kill -s SIGKILL "$primary"

echo "A aguardar ${session_wait_seconds}s pela expiracao da sessao ZooKeeper..."
sleep "$session_wait_seconds"

echo
echo "SEM PRIMARY: o primary foi morto e as duas backups estao paradas."
echo "A shard fica sem replicas ativas durante ${leaderless_seconds}s:"
for ((remaining = leaderless_seconds; remaining > 0; remaining--)); do
    printf '  sem primary... %2d s\r' "$remaining"
    sleep 1
done
printf '  janela sem primary concluida.          \n'

echo "A arrancar as backups; vao publicar os candidatos e eleger um novo primary..."
docker compose start "${backups[@]}"
backups_stopped=0

echo "A aguardar uma eleicao com epoca superior a $initial_epoch (ate ${max_wait_seconds}s)..."
new_leader=""
elapsed=0
while [[ -z "$new_leader" && $elapsed -lt $max_wait_seconds ]]; do
    candidate="$(latest_election)"
    if [[ "$candidate" =~ ^([123]):([0-9]+)$ ]] && (( BASH_REMATCH[2] > initial_epoch )); then
        new_leader="$candidate"
        break
    fi
    sleep 1
    elapsed=$((elapsed + 1))
done

if [[ -z "$new_leader" ]]; then
    echo "Erro: nao apareceu uma nova mensagem de eleicao ao fim de ${max_wait_seconds}s." >&2
    docker compose logs --since 3m --no-color shard0-r1 shard0-r2 shard0-r3 >&2
    exit 1
fi

echo
echo "Novo primary eleito: replica $new_leader."
echo "Estado das replicas:"
docker compose ps shard0-r1 shard0-r2 shard0-r3
echo
echo "Mensagens de falha e eleicao nos logs:"
docker compose logs --since 3m --no-color shard0-r1 shard0-r2 shard0-r3 |
    grep -E 'Morreu o|Primary inicial do shard 0 publicado|eleita primary do shard 0' || true
echo
echo "O contentor do primary antigo ($primary) fica parado; para o reintegrar:"
echo "  docker compose start $primary"
