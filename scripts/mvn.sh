#!/usr/bin/env bash
# Corre o Maven dentro de um contentor: não é preciso ter Java nem Maven instalados.
# As dependências ficam guardadas no volume "tfd-m2" entre execuções.
#
# Uso: scripts/mvn.sh <argumentos do mvn>
#
#   scripts/mvn.sh test                          todos os testes
#   scripts/mvn.sh test -Dtest=PortfolioControllerTest   uma classe de testes
#   scripts/mvn.sh verify                        compilar e testar (antes de juntar à main)
set -euo pipefail

cd "$(dirname "$0")/.."

# No Git Bash (Windows) os caminhos têm de ir no formato C:/... e sem conversão automática.
if pwd -W >/dev/null 2>&1; then
    export MSYS_NO_PATHCONV=1
    projeto="$(pwd -W)"
else
    projeto="$(pwd)"
fi

exec docker run --rm \
    -v "$projeto:/build" \
    -v tfd-m2:/root/.m2 \
    -w /build \
    maven:3.9-eclipse-temurin-21 \
    mvn -B "$@"
