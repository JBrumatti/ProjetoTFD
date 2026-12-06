# Corre o Maven dentro de um contentor: não é preciso ter Java nem Maven instalados.
# As dependências ficam guardadas no volume "tfd-m2" entre execuções.
#
# Uso (PowerShell): scripts\mvn.ps1 <argumentos do mvn>
#
#   scripts\mvn.ps1 test                          todos os testes
#   scripts\mvn.ps1 test "-Dtest=PortfolioControllerTest"   uma classe de testes
#   scripts\mvn.ps1 verify                        compilar e testar (antes de juntar à main)
#
# Se o PowerShell recusar correr scripts:
#   powershell -ExecutionPolicy Bypass -File scripts\mvn.ps1 test

$projeto = Split-Path -Parent $PSScriptRoot

docker run --rm `
    -v "${projeto}:/build" `
    -v tfd-m2:/root/.m2 `
    -w /build `
    maven:3.9-eclipse-temurin-21 `
    mvn -B @args
exit $LASTEXITCODE
