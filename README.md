# Projeto de Tolerância a Faltas Distribuída — Grupo 5 (2026/27)

Este README serve de guia para conhecer o projeto e fazer uma demonstração ao professor. Inclui os comandos de arranque, chamadas à API, observação do ZooKeeper, testes e cenários de falha. Os dados são fictícios e destinam-se às demonstrações.

> **Antes da apresentação:** lê a secção [Limites importantes da demonstração](#limites-importantes-da-demonstração). Há cenários que os testes simulam, mas que não se conseguem demonstrar de forma fiável com o Docker Compose atual.

## 1. O que o sistema faz

O sistema compra e vende ações para contas pré-carregadas. Está dividido em dois shards. Cada conta pertence a um shard através de `shardId = userId mod 2`; cada shard tem três réplicas, com um primary e dois backups. Cada réplica corre num processo/contentor separado e tem o seu próprio ficheiro SQLite.

```text
Cliente HTTP
    │ pedido a qualquer réplica
    ▼
API REST → encaminhamento → primary do shard da conta
                              │
                              ▼
                         FIFO → URB → TCP
                          │             │
                          ▼             └── mensagens para as réplicas do mesmo shard
                    ledger SQLite local em cada réplica

ZooKeeper: coordena réplicas ativas, primary, épocas e prontidão.
            Não guarda saldos, carteiras nem histórico.
```

O sistema usa Java 21, Spring Boot, SQLite, Docker Compose e um ensemble ZooKeeper de três instâncias. A comunicação de replicação usa TCP ponto a ponto e FIFO-URB; ZooKeeper não substitui esse protocolo.

## 2. Componentes que podes explicar

| Parte | Responsabilidade |
|---|---|
| API (`api`) | Recebe pedidos HTTP, valida os campos e transforma erros em respostas HTTP. |
| Domínio (`domain`) | Valida compras e vendas, calcula preços/saldos e aplica idempotência por `requestId`. |
| Encaminhamento (`routing`) | Calcula o shard da conta, encontra o primary e encaminha pedidos recebidos por backups. |
| Canal TCP (`communication`) | Envia bytes entre réplicas, retransmite até ao ACK do canal e elimina duplicados durante a execução do processo. |
| URB (`replication.urb.Urb`) | Dissemina mensagens e decide quando todas as réplicas não suspeitas as receberam. |
| FIFO (`replication.urb.Fifo`) | Numera e aplica as operações pela sequência, sem saltar entradas. |
| Coordenação (`coordination`) | Usa ZooKeeper para publicar réplicas, primary, épocas, resumos dos logs e prontidão. |
| Armazenamento (`storage`) | Guarda saldo, posições, histórico e resultados de pedidos localmente em SQLite. |
| Transferência de estado (`replication.StateTransfer`) | Pede e envia entradas em falta para uma réplica que está a recuperar ou para sincronizar um backup. |

### Três acontecimentos diferentes

1. **Recebida/entregue pelo URB:** as réplicas exigidas receberam a mensagem e o URB passa-a ao FIFO.
2. **Persistida:** o FIFO aplica a entrada e o ledger grava-a numa transação local SQLite.
3. **Confirmada:** o serviço devolve sucesso ao cliente depois das verificações necessárias.

Um ACK de receção não significa que a operação já esteja gravada. Esta distinção é central para explicar a durabilidade.

## 3. Preparação

### Requisitos

- Docker Desktop instalado e iniciado (Docker Compose incluído).
- PowerShell na pasta do repositório, no Windows, ou Bash no Linux.
- Para compilar/testar fora do Docker: Java 21 e Maven. Em alternativa, no Windows usa `scripts/mvn.ps1` e no Linux `scripts/mvn.sh`; ambos executam Maven em contentor.

Confirma que estás na pasta certa e que o Docker está disponível:

```powershell
Get-Location
docker version
docker compose version
```

No Linux, usa `pwd` em vez de `Get-Location`; os comandos Docker são iguais:

```bash
pwd
docker version
docker compose version
```

### Serviços, portas e contas de demonstração

| Serviço | Porta HTTP no computador | Shard | Réplica |
|---|---:|---:|---:|
| `shard0-r1` | 8001 | 0 | 1 |
| `shard0-r2` | 8002 | 0 | 2 |
| `shard0-r3` | 8003 | 0 | 3 |
| `shard1-r1` | 8011 | 1 | 1 |
| `shard1-r2` | 8012 | 1 | 2 |
| `shard1-r3` | 8013 | 1 | 3 |

O shard 0 contém as contas pares; o shard 1 contém as ímpares. Exemplos: conta 42 pertence ao shard 0 e conta 43 ao shard 1. Existem contas de 1 a 10, além das contas 42 e 43. As contas 42 e 43 começam com 1 000,00 €. As restantes começam com 10 000,00 €.

Catálogo de preços fixos:

| Símbolo | Preço por ação |
|---|---:|
| ACME | 100,00 € |
| GLOBEX | 42,50 € |
| INITECH | 15,75 € |
| UMBRELLA | 250,00 € |
| WAYNE | 980,00 € |

Portas do ZooKeeper no computador: 32181, 32182 e 32183. Dentro dos contentores, o ensemble usa a porta 2181. A porta TCP de replicação 9000 é acessível apenas dentro da rede Docker, não é publicada no computador.

## 4. Arrancar e parar o sistema

### Arranque completo

Na primeira utilização, constrói as imagens e arranca os três ZooKeepers e as seis réplicas:

```powershell
docker compose up -d --build
docker compose ps -a
```

No Linux, os comandos Docker Compose são iguais:

```bash
docker compose up -d --build
docker compose ps -a
```

Espera que as réplicas fiquem saudáveis. Podes observar o arranque com:

```powershell
docker compose logs -f shard0-r1
```

Linux:

```bash
docker compose logs -f shard0-r1
```

Sai do seguimento dos logs com `Ctrl+C`; isso não pára o contentor.

Verifica o estado de cada API:

```powershell
curl.exe -i http://localhost:8001/actuator/health
curl.exe -i http://localhost:8002/actuator/health
curl.exe -i http://localhost:8003/actuator/health
curl.exe -i http://localhost:8011/actuator/health
curl.exe -i http://localhost:8012/actuator/health
curl.exe -i http://localhost:8013/actuator/health
```

No Linux, usa `curl` (sem o sufixo `.exe`):

```bash
curl -i http://localhost:8001/actuator/health
curl -i http://localhost:8002/actuator/health
curl -i http://localhost:8003/actuator/health
curl -i http://localhost:8011/actuator/health
curl -i http://localhost:8012/actuator/health
curl -i http://localhost:8013/actuator/health
```

O resultado saudável inclui `"status":"UP"`. A interface Swagger está em `http://localhost:8001/swagger-ui.html`.

### Parar sem apagar os dados

```powershell
docker compose down
```

Linux (o comando é igual):

```bash
docker compose down
```

Os volumes SQLite e ZooKeeper ficam guardados. Ao arrancar novamente, os mesmos dados persistentes são reutilizados.

### Recomeçar do zero

**Atenção: isto apaga os dados das réplicas e do ZooKeeper.** Usa apenas quando queres uma demonstração limpa:

```powershell
docker compose down -v
docker compose up -d --build
docker compose ps -a
```

Linux:

```bash
docker compose down -v
docker compose up -d --build
docker compose ps -a
```

Não uses `down -v` se quiseres manter compras ou o estado da eleição.

## 5. Roteiro de apresentação

Uma apresentação completa pode seguir esta ordem. Mantém duas janelas de terminal abertas (PowerShell ou Bash): uma para comandos e outra para logs ou cliente ZooKeeper. Os comandos `docker compose` e os comandos escritos dentro do prompt `zkCli` são iguais nos dois sistemas. Os blocos Bash abaixo mostram as diferenças de shell, HTTP e Maven.

### Passo 1 — Apresentar a arquitetura

Mostra o diagrama da secção 1 e explica:

- `userId mod 2` escolhe o shard;
- os pedidos podem entrar por qualquer API;
- só o primary do shard executa escritas; as outras réplicas encaminham o pedido;
- cada réplica tem armazenamento local;
- ZooKeeper coordena a liderança e não transporta os dados das contas.

### Passo 2 — Mostrar os contentores e a saúde

```powershell
docker compose ps -a
curl.exe -i http://localhost:8001/actuator/health
```

Linux/Bash (usa `curl` sem `.exe`; os comandos Docker são iguais):

```bash
docker compose ps -a
curl -i http://localhost:8001/actuator/health
```

Explica que são processos independentes e que as seis APIs usam portas diferentes no computador. Os peers de replicação falam entre si pela porta 9000 dentro da rede Docker.

### Passo 3 — Mostrar o registo no ZooKeeper

Verifica o estado do ensemble:

```powershell
docker compose exec zk1 zkServer.sh status
docker compose exec zk2 zkServer.sh status
docker compose exec zk3 zkServer.sh status
```

Linux: estes comandos Docker Compose são iguais.

Abre o cliente ZooKeeper:

```powershell
docker compose exec zk1 zkCli.sh -server localhost:2181
```

Linux: o comando é igual; também são iguais os comandos introduzidos depois de abrir o prompt `zkCli`.

No prompt do `zkCli`, executa cada linha separadamente:

```text
ls /tfd/replicas/0
get /tfd/replicas/0/1
get /tfd/shards/0/leader
get /tfd/shards/0/epoch
get /tfd/shards/0/leader-ready
ls /tfd/shards/0/candidates
get /tfd/shards/0/candidates/2
get /tfd/shards/0/candidates/3
quit
```

Num arranque limpo, espera ver as réplicas `[1, 2, 3]`, o endereço HTTP `http://shard0-r1:8080`, o primary `1:1` e época `1`. `leader-ready` deve corresponder à época 1 e indicar `true` quando há um backup em dia. Os nós `candidates` contêm identificador, sequência e hashes cumulativos do log — não contêm os saldos nem o histórico.

Explica a diferença entre nós persistentes e efémeros: o nó da réplica ativa e o nó do primary desaparecem se a sessão ZooKeeper expirar; o contador de época permanece e avança.

### Como mostrar os pedidos: navegador e PowerShell

Podes usar as duas formas na apresentação. O navegador é útil para deixar carteiras e históricos abertos e visíveis; o PowerShell é útil para executar pedidos reproduzíveis e guardar o mesmo corpo JSON para repetir um `POST`. O Swagger permite também executar `POST` através de uma interface gráfica.

**Preparar seis abas do navegador:** abre o Swagger de cada réplica. Assim podes enviar pedidos por cada uma das seis APIs:

| Réplica | Shard | API | Swagger |
|---|---:|---|---|
| `shard0-r1` | 0 | <http://localhost:8001> | <http://localhost:8001/swagger-ui.html> |
| `shard0-r2` | 0 | <http://localhost:8002> | <http://localhost:8002/swagger-ui.html> |
| `shard0-r3` | 0 | <http://localhost:8003> | <http://localhost:8003/swagger-ui.html> |
| `shard1-r1` | 1 | <http://localhost:8011> | <http://localhost:8011/swagger-ui.html> |
| `shard1-r2` | 1 | <http://localhost:8012> | <http://localhost:8012/swagger-ui.html> |
| `shard1-r3` | 1 | <http://localhost:8013> | <http://localhost:8013/swagger-ui.html> |

Deixa também abertas as leituras das duas contas em todas as réplicas:

| Conta | Réplica 1 | Réplica 2 | Réplica 3 |
|---|---|---|---|
| 42, shard 0 | <http://localhost:8001/users/42/portfolio> | <http://localhost:8002/users/42/portfolio> | <http://localhost:8003/users/42/portfolio> |
| 43, shard 1 | <http://localhost:8011/users/43/portfolio> | <http://localhost:8012/users/43/portfolio> | <http://localhost:8013/users/43/portfolio> |

Também abre o histórico da conta 42, por exemplo em <http://localhost:8001/users/42/trades>, e o da conta 43 em <http://localhost:8011/users/43/trades>.

As páginas de carteira e histórico fazem pedidos `GET` e podem ser abertas diretamente na barra de endereços. Para testar uma escrita por uma réplica, usa o Swagger dessa réplica: expande `POST /users/{id}/buy` ou `POST /users/{id}/sell`, seleciona **Try it out**, preenche `id`, cola o JSON e seleciona **Execute**. A resposta e o código HTTP aparecem na página. Para comparar as réplicas, atualiza as abas com `Ctrl+R` depois da escrita.

**Exercício para percorrer as seis entradas:** faz uma compra da conta 42 no Swagger de `shard0-r1`; depois repete exatamente o mesmo pedido, com o mesmo `requestId`, nos Swaggers de `shard0-r2`, `shard0-r3`, `shard1-r1`, `shard1-r2` e `shard1-r3`. As seis APIs devem devolver o resultado da mesma operação, sem seis compras. Os pedidos para conta 42 chegam ao primary do shard 0; os pedidos que entram pelas APIs do shard 1 são encaminhados entre shards. Depois atualiza o histórico da conta 42 e confirma que só existe uma entrada para esse `requestId`. Repete o exercício com a conta 43 e um `requestId` diferente para testar o shard 1.

Para cada repetição, usa os mesmos `symbol`, `quantity` e `requestId`. Alterar os parâmetros mantendo o identificador é um conflito, não uma nova compra.

**Usar PowerShell:** os blocos `Invoke-RestMethod` abaixo fazem os mesmos pedidos sem Swagger. Para leituras, também podes usar `curl.exe`; a resposta aparece no terminal. Em ambos os casos estás a chamar os mesmos endpoints da mesma API.

### Passo 4 — Mostrar uma leitura e o sharding

Abre as abas de carteira das contas 42 e 43 nas seis réplicas (tabela acima). Para demonstrar encaminhamento, começa pela conta 42 na réplica 2, que não é o primary inicial. A barra de endereço faz o pedido `GET`:

<http://localhost:8002/users/42/portfolio>

Para mostrar a mesma leitura no PowerShell:

```powershell
curl.exe -i http://localhost:8002/users/42/portfolio
```

Linux:

```bash
curl -i http://localhost:8002/users/42/portfolio
```

Agora abre a carteira da conta 43 através da réplica 2 do shard 0. O encaminhamento deve levá-la ao shard 1:

<http://localhost:8002/users/43/portfolio>

O mesmo pedido no PowerShell:

```powershell
curl.exe -i http://localhost:8002/users/43/portfolio
```

Linux:

```bash
curl -i http://localhost:8002/users/43/portfolio
```

Explica que a conta 42 vai para o shard 0 e a conta 43 para o shard 1; a réplica de entrada resolve o primary e encaminha o pedido. O corpo da carteira inclui saldo e posições.

### Passo 5 — Mostrar uma compra, carteira e histórico

Usa um `requestId` novo para cada pedido de escrita. Este exemplo compra duas ações ACME para a conta 42, por um total de 200 €.

**Pelo navegador/Swagger:** abre <http://localhost:8001/swagger-ui.html>, expande `POST /users/{id}/buy`, seleciona **Try it out**, indica `id` como `42`, e usa este corpo. Seleciona **Execute** e mostra a resposta da compra:

```json
{
  "symbol": "ACME",
  "quantity": 2,
  "requestId": "apresentacao-42-compra-001"
}
```

**Pelo PowerShell:** executa o mesmo pedido. Guardamos o JSON em `$buy` para poderes repetir exatamente a mesma escrita no passo seguinte:

```powershell
$buy = @{
    symbol = 'ACME'
    quantity = 2
    requestId = 'apresentacao-42-compra-001'
} | ConvertTo-Json

Invoke-RestMethod -Method Post `
    -Uri 'http://localhost:8002/users/42/buy' `
    -ContentType 'application/json' `
    -Body $buy
```

Linux/Bash, para fazer o mesmo `POST`:

```bash
curl -i -X POST http://localhost:8002/users/42/buy \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"ACME","quantity":2,"requestId":"apresentacao-42-compra-001"}'
```

Atualiza as abas do navegador da carteira e do histórico da conta 42 (`Ctrl+R`). Também podes mostrar os mesmos `GET` pelo PowerShell:

```powershell
Invoke-RestMethod -Method Get -Uri 'http://localhost:8001/users/42/portfolio'
Invoke-RestMethod -Method Get -Uri 'http://localhost:8003/users/42/trades'
```

Linux/Bash:

```bash
curl -i http://localhost:8001/users/42/portfolio
curl -i http://localhost:8003/users/42/trades
```

O resultado da compra inclui `tradeId`, `requestId`, preço, total e saldo resultante. A carteira deve refletir duas ações ACME e saldo 800,00 €.

### Passo 6 — Demonstrar idempotência

Repete exatamente o mesmo pedido, com o mesmo `requestId` e mesmos parâmetros. Pelo Swagger, volta a executar `POST /users/{id}/buy` com `id` `42` e o mesmo corpo acima. Pelo PowerShell, usa novamente `$buy`:

```powershell
Invoke-RestMethod -Method Post `
    -Uri 'http://localhost:8003/users/42/buy' `
    -ContentType 'application/json' `
    -Body $buy

Invoke-RestMethod -Method Get -Uri 'http://localhost:8001/users/42/trades'
```

Linux/Bash, repetindo a mesma compra para demonstrar idempotência e consultando o histórico:

```bash
curl -i -X POST http://localhost:8003/users/42/buy \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"ACME","quantity":2,"requestId":"apresentacao-42-compra-001"}'
curl -i http://localhost:8001/users/42/trades
```

Atualiza a aba do histórico (`Ctrl+R`): deve conter apenas uma entrada com esse `requestId`. Para mostrar o conflito no Swagger, executa de novo a compra com o mesmo `requestId`, mas altera `quantity` para `3`; pelo PowerShell, faz o mesmo com este corpo:

```powershell
$conflict = @{
    symbol = 'ACME'
    quantity = 3
    requestId = 'apresentacao-42-compra-001'
} | ConvertTo-Json

try {
    Invoke-RestMethod -Method Post `
        -Uri 'http://localhost:8001/users/42/buy' `
        -ContentType 'application/json' `
        -Body $conflict
} catch {
    $_.ErrorDetails.Message
}
```

Linux/Bash, repetir o `requestId` com parâmetros diferentes (espera-se `409 REQUEST_ID_CONFLICT`):

```bash
curl -i -X POST http://localhost:8001/users/42/buy \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"ACME","quantity":3,"requestId":"apresentacao-42-compra-001"}'
```

Deve ser um conflito `409 REQUEST_ID_CONFLICT`, sem alterar a carteira.

### Passo 7 — Demonstrar venda

Vende uma das duas ações compradas. Usa outro `requestId`. No Swagger, expande `POST /users/{id}/sell`, seleciona **Try it out**, indica `id` `42` e cola o mesmo JSON abaixo. No PowerShell, executa-o assim:

```powershell
$sell = @{
    symbol = 'ACME'
    quantity = 1
    requestId = 'apresentacao-42-venda-001'
} | ConvertTo-Json

Invoke-RestMethod -Method Post `
    -Uri 'http://localhost:8002/users/42/sell' `
    -ContentType 'application/json' `
    -Body $sell

Invoke-RestMethod -Method Get -Uri 'http://localhost:8001/users/42/portfolio'
Invoke-RestMethod -Method Get -Uri 'http://localhost:8001/users/42/trades'
```

Linux/Bash:

```bash
curl -i -X POST http://localhost:8002/users/42/sell \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"ACME","quantity":1,"requestId":"apresentacao-42-venda-001"}'
curl -i http://localhost:8001/users/42/portfolio
curl -i http://localhost:8001/users/42/trades
```

Atualiza também as abas de carteira e histórico no navegador. O saldo volta a 900,00 € e a posição ACME fica em uma ação.

### Passo 8 — Mostrar validações e erros

O endpoint devolve erros diferentes para situações diferentes (I20). Podes enviar os exemplos pelo PowerShell com `curl.exe -i`, que mostra o estado HTTP e o corpo; ou pelo Swagger, expandindo o endpoint de compra, escolhendo **Try it out**, preenchendo os mesmos campos e selecionando **Execute**. No Swagger, o código HTTP e a resposta também ficam visíveis junto ao pedido.

Símbolo que não existe:

```powershell
curl.exe -i -X POST http://localhost:8001/users/42/buy `
  -H "Content-Type: application/json" `
  -d '{"symbol":"INEXISTENTE","quantity":1,"requestId":"demo-invalid-symbol"}'
```

Linux/Bash:

```bash
curl -i -X POST http://localhost:8001/users/42/buy \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"INEXISTENTE","quantity":1,"requestId":"demo-invalid-symbol"}'
```

Saldo insuficiente (WAYNE custa 980 €, acima dos 900 € restantes após os exemplos anteriores):

```powershell
curl.exe -i -X POST http://localhost:8001/users/42/buy `
  -H "Content-Type: application/json" `
  -d '{"symbol":"WAYNE","quantity":1,"requestId":"demo-insufficient-funds"}'
```

Linux/Bash:

```bash
curl -i -X POST http://localhost:8001/users/42/buy \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"WAYNE","quantity":1,"requestId":"demo-insufficient-funds"}'
```

Conta inexistente:

```powershell
curl.exe -i http://localhost:8001/users/999/portfolio
```

Linux/Bash:

```bash
curl -i http://localhost:8001/users/999/portfolio
```

Mostra que as respostas de erro têm um código estável (`code`) e formato Problem Details. A operação recusada não altera o saldo nem o histórico.

### Passo 9 — Mostrar que cada réplica tem o seu estado persistente

Atualiza (`Ctrl+R`) as seis abas de carteira da conta 42 e da conta 43. Dentro de cada conta, as três réplicas do respetivo shard devem mostrar o mesmo saldo e posições. Para comparar pelo terminal, por exemplo para a conta 42:

```powershell
curl.exe -s http://localhost:8001/users/42/portfolio
curl.exe -s http://localhost:8002/users/42/portfolio
curl.exe -s http://localhost:8003/users/42/portfolio
```

Linux/Bash:

```bash
curl -s http://localhost:8001/users/42/portfolio
curl -s http://localhost:8002/users/42/portfolio
curl -s http://localhost:8003/users/42/portfolio
```

As respostas devem coincidir depois de uma escrita concluída. A sequência e o histórico são gravados no SQLite local de cada réplica; os volumes são separados no `docker-compose.yml`.

### Passo 10 — Explicar e inspecionar FIFO-URB

Segue os logs enquanto fazes outra compra com um novo `requestId`:

```powershell
docker compose logs -f shard0-r1 shard0-r2 shard0-r3
```

Linux: o comando é igual. Para executar os testes no Linux, usa o script Bash do projeto:

```bash
docker compose logs -f shard0-r1 shard0-r2 shard0-r3
scripts/mvn.sh test -Dtest=UrbFifoTest
scripts/mvn.sh test -Dtest=ReliableTcpChannelTest
```

Explica o percurso:

1. `TradingService` valida a escrita e confirma que a réplica pode atuar como primary.
2. `Fifo.broadcast` atribui uma sequência global no shard e cria a mensagem com época.
3. `Urb.broadcast` regista a receção local e dissemina o `MSG`.
4. As réplicas recebem, reenviam a mensagem e enviam `ACK` de receção.
5. O URB entrega quando todas as réplicas não suspeitas receberam a mensagem (I18).
6. O FIFO só aplica a sequência seguinte; se uma entrada chegar fora de ordem, fica pendente.
7. `Ledger.commit` persiste a entrada localmente; o serviço só então pode terminar a resposta de sucesso.

Um ACK do canal TCP confirma que o handler do recetor aceitou os bytes; um ACK do URB informa quais réplicas receberam a mensagem. Nenhum destes ACK, isoladamente, significa que o SQLite já gravou a operação.

Podes executar os testes que exercitam estes casos:

```powershell
.\scripts\mvn.ps1 test "-Dtest=UrbFifoTest"
.\scripts\mvn.ps1 test "-Dtest=ReliableTcpChannelTest"
```

No Linux, usa `scripts/mvn.sh`:

```bash
scripts/mvn.sh test -Dtest=UrbFifoTest
scripts/mvn.sh test -Dtest=ReliableTcpChannelTest
```

`UrbFifoTest` usa um transporte simulado para controlar ordem, perdas e suspeitas. Não é uma demonstração visual de mensagens de rede reais.

### Passo 11 — Demonstrar eleição do primary

Faz este cenário apenas depois de as compras estarem replicadas e confirma que as três réplicas estão saudáveis. A sessão ZooKeeper tem um timeout de 10 segundos; dá cerca de 15 segundos para a expiração e eleição.

Antes da falha, regista o primary/época no ZooKeeper como no Passo 3. Num arranque limpo do shard 0, o primary inicial é a réplica 1 na época 1.

Fecha o cliente `zkCli` se ainda estiver aberto e termina abruptamente o primary:

```powershell
docker compose kill -s SIGKILL shard0-r1
Start-Sleep -Seconds 15
docker compose ps -a
```

Linux/Bash (Docker Compose é igual; `sleep 15` substitui `Start-Sleep`):

```bash
docker compose kill -s SIGKILL shard0-r1
sleep 15
docker compose ps -a
```

Consulta a eleição nos nós restantes:

```powershell
docker compose exec zk2 zkCli.sh -server localhost:2181
```

Linux: o comando é igual. Os comandos digitados no prompt `zkCli` também são iguais.

No prompt:

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
get /tfd/shards/0/epoch
get /tfd/shards/0/leader-ready
quit
```

Com os logs dos dois backups iguais, espera que a réplica 2 vença o desempate e seja publicada como `2:2` (réplica 2, época 2). A réplica 1 deve desaparecer da lista de réplicas ativas. O primary antigo não volta a ser primary automaticamente.

**Para mostrar a sincronização da réplica que regressa**, cria uma entrada nova enquanto a réplica 1 está parada. Envia-a ao novo primary, a réplica 2:

```powershell
$catchupTrade = @{
    symbol = 'ACME'
    quantity = 1
    requestId = 'apresentacao-reintegracao-42-001'
} | ConvertTo-Json

Invoke-RestMethod -Method Post `
    -Uri 'http://localhost:8002/users/42/buy' `
    -ContentType 'application/json' `
    -Body $catchupTrade
```

Linux/Bash:

```bash
curl -i -X POST http://localhost:8002/users/42/buy \
  -H 'Content-Type: application/json' \
  -d '{"symbol":"ACME","quantity":1,"requestId":"apresentacao-reintegracao-42-001"}'
```

Este pedido é feito quando a réplica 1 está parada. Assim, quando voltar, o seu log fica atrás e tem de pedir ao primary as entradas em falta. Confirma que a compra aparece no histórico através da réplica ativa:

```powershell
curl.exe -i http://localhost:8003/users/42/portfolio
curl.exe -i http://localhost:8003/users/42/trades
docker compose logs --since 3m shard0-r2 shard0-r3
```

Linux/Bash:

```bash
curl -i http://localhost:8003/users/42/portfolio
curl -i http://localhost:8003/users/42/trades
docker compose logs --since 3m shard0-r2 shard0-r3
```

Agora inicia a réplica antiga. Ela deve atualizar o log antes de voltar a aparecer como ativa, e continua backup, sem recuperar a liderança:

```powershell
docker compose start shard0-r1
Start-Sleep -Seconds 10
docker compose logs --since 3m shard0-r1 shard0-r2
docker compose exec zk1 zkCli.sh -server localhost:2181
```

Linux/Bash (`sleep 10` substitui `Start-Sleep`):

```bash
docker compose start shard0-r1
sleep 10
docker compose logs --since 3m shard0-r1 shard0-r2
docker compose exec zk1 zkCli.sh -server localhost:2181
```

No prompt:

```text
get /tfd/shards/0/leader
get /tfd/shards/0/epoch
ls /tfd/replicas/0
get /tfd/shards/0/candidates/1
get /tfd/shards/0/candidates/2
quit
```

O primary deve continuar na época 2. A réplica 1 só volta a aparecer em `/tfd/replicas/0` depois de estar sincronizada; os resumos `candidates/1` e `candidates/2` devem mostrar a mesma sequência final e hashes compatíveis. Nos logs, procura a mensagem de reintegração da réplica 1. Se ainda não aparecer, espera mais alguns segundos e consulta novamente. A API da réplica 1 encaminha as leituras para o primary atual; por isso, usa a lista de réplicas ativas e os resumos do ZooKeeper para mostrar que a reintegração terminou.

### Passo 12 — Mostrar isolamento entre shards

Com os dois shards ativos, consulta ambas as contas:

```powershell
curl.exe -i http://localhost:8003/users/42/portfolio
curl.exe -i http://localhost:8013/users/43/portfolio
```

Linux/Bash:

```bash
curl -i http://localhost:8003/users/42/portfolio
curl -i http://localhost:8013/users/43/portfolio
```

Explica que as réplicas, logs e falhas são separados por shard. Não mates uma réplica durante a apresentação final sem ter tempo para esperar a expiração da sessão e confirmar o estado.

## 6. API REST: referência rápida

| Operação | Método e caminho | Corpo |
|---|---|---|
| Comprar | `POST /users/{id}/buy` | `{"symbol":"ACME","quantity":1,"requestId":"id-unico"}` |
| Vender | `POST /users/{id}/sell` | `{"symbol":"ACME","quantity":1,"requestId":"id-unico"}` |
| Carteira | `GET /users/{id}/portfolio` | sem corpo |
| Histórico | `GET /users/{id}/trades` | sem corpo |

`symbol` tem de existir, `quantity` tem de ser positiva e `requestId` tem de ser único por conta. Ao repetir um pedido por timeout ou indisponibilidade, reutiliza o mesmo `requestId` e os mesmos parâmetros.

| Situação | HTTP | `code` |
|---|---:|---|
| Conta não existe | 404 | `ACCOUNT_NOT_FOUND` |
| Símbolo inválido | 400 | `INVALID_SYMBOL` |
| Quantidade inválida/pedido mal formado | 400 | `INVALID_QUANTITY` ou `INVALID_REQUEST` |
| Saldo insuficiente | 422 | `INSUFFICIENT_FUNDS` |
| Ações insuficientes para vender | 422 | `INSUFFICIENT_SHARES` |
| `requestId` repetido com dados diferentes | 409 | `REQUEST_ID_CONFLICT` |
| Shard/primary indisponível | 503 | `SHARD_UNAVAILABLE` |

O Swagger UI fica em `http://localhost:8001/swagger-ui.html`; a verificação de saúde fica em `/actuator/health`.

## 7. Configuração e observação do ZooKeeper

| Caminho | Conteúdo/função |
|---|---|
| `/tfd/replicas/{shardId}/{replicaId}` | Endereço HTTP da réplica ativa; nó efémero. |
| `/tfd/shards/{shardId}/leader` | Réplica primary e época atual; nó efémero. |
| `/tfd/shards/{shardId}/epoch` | Contador persistente de épocas. |
| `/tfd/shards/{shardId}/leader-ready` | Indica se o primary dessa época está pronto para servir. |
| `/tfd/shards/{shardId}/last-leader` | Identidade do primary anterior, excluído da eleição seguinte. |
| `/tfd/shards/{shardId}/candidates/{replicaId}` | Sequência e hashes cumulativos do log, sem dados das contas. |

Comandos de diagnóstico úteis:

```powershell
docker compose exec zk1 zkServer.sh status
docker compose logs --since 5m zk1 zk2 zk3
docker compose logs --since 5m shard0-r1 shard0-r2 shard0-r3
docker compose logs --since 5m shard1-r1 shard1-r2 shard1-r3
```

Cada réplica verifica a coordenação periodicamente. Uma nova época é propagada ao FIFO-URB para que mensagens de épocas anteriores sejam rejeitadas. Um timeout ou uma resposta 503 não prova, por si só, que o primary morreu.

## 8. Testes automatizados

Executar todos os testes e a verificação Maven dentro de Docker:

```powershell
.\scripts\mvn.ps1 test
.\scripts\mvn.ps1 verify
```

No Linux/Bash, usa `scripts/mvn.sh`:

```bash
scripts/mvn.sh test
scripts/mvn.sh verify
```

Se o PowerShell bloquear a execução do script:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\mvn.ps1 test
powershell -ExecutionPolicy Bypass -File scripts\mvn.ps1 verify
```

Este bypass é específico do PowerShell. No Linux, executa diretamente `scripts/mvn.sh test` e `scripts/mvn.sh verify` como indicado abaixo.

Executar uma classe específica:

```powershell
.\scripts\mvn.ps1 test "-Dtest=TradingControllerTest"
.\scripts\mvn.ps1 test "-Dtest=TradingServiceTest"
.\scripts\mvn.ps1 test "-Dtest=UrbFifoTest"
.\scripts\mvn.ps1 test "-Dtest=ReliableTcpChannelTest"
.\scripts\mvn.ps1 test "-Dtest=ZooKeeperPrimaryResolverTest"
.\scripts\mvn.ps1 test "-Dtest=LogElectionPolicyTest"
.\scripts\mvn.ps1 test "-Dtest=EntryFailureScenariosTest"
```

Linux/Bash:

```bash
scripts/mvn.sh test -Dtest=TradingControllerTest
scripts/mvn.sh test -Dtest=TradingServiceTest
scripts/mvn.sh test -Dtest=UrbFifoTest
scripts/mvn.sh test -Dtest=ReliableTcpChannelTest
scripts/mvn.sh test -Dtest=ZooKeeperPrimaryResolverTest
scripts/mvn.sh test -Dtest=LogElectionPolicyTest
scripts/mvn.sh test -Dtest=EntryFailureScenariosTest
```

Os testes cobrem, entre outros aspetos, API e erros, regras de compra/venda, idempotência, entrega FIFO, épocas, eleição por resumo de log, encaminhamento e falhas simuladas. Os testes unitários de falhas não substituem uma demonstração de falhas reais de rede no Compose.

Com Java 21 e Maven instalados, também podes executar `mvn test` ou `mvn verify`.

## 9. Injeção manual de falhas

O script `scripts/falhas.sh` funciona em Bash/Git Bash/WSL. No PowerShell, usa os comandos Docker equivalentes indicados abaixo. As réplicas não têm reinício automático; as falhas são controladas manualmente.

| Ação | Bash | PowerShell |
|---|---|---|
| Paragem limpa | `scripts/falhas.sh parar shard0-r1` | `docker compose stop shard0-r1` |
| Crash abrupto | `scripts/falhas.sh matar shard0-r1` | `docker compose kill -s SIGKILL shard0-r1` |
| Reiniciar parado | `scripts/falhas.sh reiniciar shard0-r1` | `docker compose start shard0-r1` |
| Pausar processo | `scripts/falhas.sh pausar shard0-r1` | `docker compose pause shard0-r1` |
| Retomar processo | `scripts/falhas.sh retomar shard0-r1` | `docker compose unpause shard0-r1` |
| Isolar da rede | `scripts/falhas.sh isolar shard0-r1` | ver abaixo |
| Religar à rede | `scripts/falhas.sh religar shard0-r1` | ver abaixo |

Isolar e religar no PowerShell:

```powershell
$container = docker compose ps -a -q shard0-r1
docker network disconnect tfd_default $container
docker network connect --alias shard0-r1 tfd_default $container
```

Linux/Bash: usa o script do projeto, que já resolve o identificador do contentor e a rede:

```bash
scripts/falhas.sh isolar shard0-r1
scripts/falhas.sh religar shard0-r1
```

Depois de `pause`, `isolar` ou `matar`, a sessão ZooKeeper pode demorar até ao timeout para expirar. Não interpretes um timeout de pedido como prova de falha. Para ensaiar, usa uma conta do shard que estás a testar e repete pedidos com o mesmo `requestId`.

## 10. Limites importantes da demonstração

- O catálogo tem preços fixos e as contas são pré-carregadas; não há mercado real nem gestão de utilizadores.
- ZooKeeper coordena liderança e descoberta, mas não replica os dados financeiros.
- O conjunto de falhas previsto é uma réplica por shard de cada vez (3 réplicas, tolerância a 1 falha).
- A eleição compara os resumos persistidos dos dois backups. Com logs iguais, vence o ID mais baixo; com logs em prefixo, vence o mais completo; com divergência, a eleição não deve avançar.
- A transferência de estado tem implementação (`StateTransfer`) e usa mensagens TCP `SYNC_REQUEST`/`SYNC_ENTRY`; o cenário real com logs divergentes deve ser ensaiado com cuidado. Os testes também cobrem transferência e divergência de forma controlada.
- O detetor de falhas depende da expiração dos nós efémeros do ZooKeeper. A suspeita é tratada como falha, mesmo que o processo ainda esteja vivo (I22).
- **Confirma antes da apresentação a ligação entre mudanças de suspeita e reavaliação do URB.** `UrbFailureDetectorBinding` só é criado quando existe a propriedade `tfd.replica.zookeeper.enabled=true`, enquanto a configuração Compose define `tfd.coordination.enabled=true`. Sem essa ligação, o detetor pode atualizar os suspeitos sem chamar imediatamente `Urb.onSuspectedChange()`. Por isso, não prometas demonstrar a continuação de escritas após suspeita de uma réplica sem primeiro corrigir/verificar esta configuração e testar o cenário.
- A regra de prontidão do primary e a promoção após falha são observáveis nos nós e logs do ZooKeeper; o cliente deve repetir um pedido 503 com o mesmo `requestId`.
- Um pedido recusado com 503 pode ter sido executado se o timeout aconteceu depois da execução. Verifica o histórico ou repete com o mesmo `requestId`; não cries outro identificador para a mesma intenção.
- A porta de replicação não é exposta ao host e os volumes são individuais por réplica.

## 11. Limpeza depois da apresentação

Para parar os serviços e conservar o estado:

```powershell
docker compose down
```

Para apagar também os volumes e recomeçar do zero noutra ocasião:

```powershell
docker compose down -v
```

## 12. Documentação do projeto

- [`docs/invariants.md`](docs/invariants.md) — invariantes e cenários de falha esperados.
- [`docs/replicacao.md`](docs/replicacao.md) — explicação do fluxo de replicação e recuperação.
- [`docs/proposta-encaminhamento.md`](docs/proposta-encaminhamento.md) — proposta e notas de encaminhamento.
- [`CONTRIBUTING.md`](CONTRIBUTING.md) — regras de trabalho com Git.
- [`AGENTS.md`](AGENTS.md) — arquitetura, regras e instruções do projeto.
