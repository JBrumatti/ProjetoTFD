#!/usr/bin/env bash
# Injeção de falhas para os cenários de demonstração.
#
# Uso: scripts/falhas.sh <ação> <serviço>
#
#   parar      <serviço>  paragem limpa da réplica (SIGTERM)
#   matar      <serviço>  paragem abrupta (SIGKILL), como um crash
#   reiniciar  <serviço>  volta a arrancar uma réplica parada (mantém o volume)
#   pausar     <serviço>  congela o processo (simula uma pausa longa / GC);
#                         a sessão ZooKeeper acaba por expirar
#   retomar    <serviço>  descongela um processo pausado
#   isolar     <serviço>  desliga o contentor da rede (partição): deixa de falar
#                         com o ZooKeeper e com as outras réplicas
#   religar    <serviço>  volta a ligar o contentor à rede
#
# Exemplos:
#   scripts/falhas.sh matar shard0-r1
#   scripts/falhas.sh isolar shard0-r1   # cenário "líder antigo"
set -euo pipefail

cd "$(dirname "$0")/.."

PROJETO="tfd"
REDE="${PROJETO}_default"

acao="${1:-}"
servico="${2:-}"

if [[ -z "$acao" || -z "$servico" ]]; then
    sed -n '2,18p' "$0"
    exit 1
fi

contentor() {
    docker compose ps -a -q "$servico"
}

case "$acao" in
    parar)     docker compose stop "$servico" ;;
    matar)     docker compose kill -s SIGKILL "$servico" ;;
    reiniciar) docker compose start "$servico" ;;
    pausar)    docker compose pause "$servico" ;;
    retomar)   docker compose unpause "$servico" ;;
    isolar)    docker network disconnect "$REDE" "$(contentor)" ;;
    religar)   docker network connect --alias "$servico" "$REDE" "$(contentor)" ;;
    *)         echo "Ação desconhecida: $acao" >&2; exit 1 ;;
esac
