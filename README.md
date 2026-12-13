# Projeto de TFD 2026/27 (Grupo 5)

Sistema de compra e venda de ações sobre uma base de dados particionada e replicada.
Há 2 shards (`shardId = userId mod 2`), cada um com 3 réplicas (1 primary e 2 backups),
e um ensemble ZooKeeper de 3 instâncias usado só para coordenação.

## Requisitos

Só é preciso o **Docker** (Docker Desktop no Windows e no macOS). A compilação e os testes
correm dentro de contentores, por isso não é preciso instalar Java nem Maven.

## Correr o sistema completo

```bash
docker compose up -d --build     # 3 ZooKeeper + 6 réplicas
docker compose ps                # estado dos contentores
docker compose logs -f shard0-r1 # logs de uma réplica
docker compose down              # parar (os dados mantêm-se)
docker compose down -v           # parar e apagar os dados
```

| Serviço | Porta no host |
|---|---|
| Shard 0: `shard0-r1`, `shard0-r2`, `shard0-r3` | 8001, 8002, 8003 |
| Shard 1: `shard1-r1`, `shard1-r2`, `shard1-r3` | 8011, 8012, 8013 |
| ZooKeeper: `zk1`, `zk2`, `zk3` | 32181, 32182, 32183 (no contentor, todos usam 2181) |

Cada réplica expõe:

- a API REST em `http://localhost:<porta>`;
- o Swagger UI em `http://localhost:<porta>/swagger-ui.html`;
- o estado em `http://localhost:<porta>/actuator/health`.

Qualquer réplica aceita pedidos de qualquer conta (Active-Active): se não for o primary do
shard da conta, reencaminha o pedido para ele e devolve a resposta dele. Se o primary não
responder, devolve 503 e o pedido pode ser repetido noutra réplica com o mesmo `requestId`.
No Compose, cada réplica publica o seu endereço HTTP em `/tfd/replicas/{shardId}/{replicaId}`,
um nó efémero do ZooKeeper. O primary é publicado em `/tfd/shards/{shardId}/leader`, também
efémero, com o identificador da réplica e a época. A prontidão do novo primary fica em
`/tfd/shards/{shardId}/leader-ready`. Os candidatos publicam apenas a sequência e hashes
cumulativos do log, não os dados das contas. Se a sessão ZooKeeper não estiver ligada, a
liderança não estiver pronta ou um nó necessário não existir, o pedido recebe 503.

**Estado atual da coordenação:** `PRIMARIES` indica o primary inicial, publicado na época 1.
Quando a sessão expira, os dois backups comparam os hashes cumulativos dos logs. Se um log for
prefixo do outro, vence o mais completo; se forem iguais, vence o identificador mais baixo. Se
os logs divergirem, não há eleição. Quando o vencedor tiver entradas que faltam ao outro backup,
o ZooKeeper regista o novo líder e a época, mas mantém a liderança não pronta: o serviço devolve
503 até o backup ser sincronizado. O backup atrasado pede as entradas em falta ao novo líder pelos
canais TCP (`SYNC_REQUEST`/`SYNC_ENTRY`) e, quando todos os backups vivos o apanham, o líder marca
a liderança como pronta. A sequência das operações continua global por shard.

**Escritas:** o primary só aceita compras e vendas quando há pelo menos um backup registado
como vivo no ZooKeeper (está em dia e recebe tudo pelo URB). Sem nenhum backup, respondem
`503 SHARD_UNAVAILABLE`, porque a escrita só ficaria no primary e perdia-se no failover (I1, I12). As leituras podem ser
encaminhadas ao primary publicado.

A porta de replicação (9000) só é acessível entre contentores.

## Canais TCP entre réplicas

O pacote `pt.tfd.communication` contém a base dos canais ponto a ponto fiáveis:

- `ReliableTcpChannel` abre um servidor TCP e envia mensagens para outra réplica;
- cada mensagem leva um UUID e um payload em bytes, até 16 MiB;
- o emissor espera por um ACK e retransmite a mesma mensagem, com o mesmo UUID, se a
  ligação falhar ou o ACK não chegar;
- o recetor chama o handler uma vez por UUID durante a execução do processo e envia o ACK
  depois de o handler aceitar a mensagem. Se o handler falhar, não confirma e permite uma
  nova tentativa;
- `PeerAddress` representa o destino e interpreta endereços no formato
  `id@host:porta`, usado na configuração `PEERS`.

**Estado atual:** o canal está ligado à camada FIFO-URB, que o usa para trocar as mensagens
de replicação entre as réplicas de um shard. A deduplicação é mantida em memória; uma réplica
reiniciada precisa de sincronizar o estado antes de voltar a participar.

## Replicação (FIFO-URB)

O primary difunde cada escrita com FIFO-URB (`pt.tfd.replication.urb`). O URB entrega uma
entrada quando **todas as réplicas não suspeitas** a receberam, e o FIFO aplica-as pela ordem
do número de sequência. O detetor de falhas é o ZooKeeper: uma réplica é suspeita quando o seu
nó em `/tfd/replicas/{shardId}` desaparece, e passa a ser tratada como falhada (as outras
ignoram as suas mensagens) até se reintegrar. Cada mensagem leva a época do líder, e as
mensagens de um líder antigo são rejeitadas.

A explicação completa, com as threads, os locks, os cenários de falha e o que ainda falta
(reintegração, sincronização depois da eleição), está em
[`docs/replicacao.md`](docs/replicacao.md).

Para executar apenas os testes do canal:

```bash
scripts/mvn.sh test -Dtest=ReliableTcpChannelTest
```

No PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\mvn.ps1 test "-Dtest=ReliableTcpChannelTest"
```

## Correr só uma réplica (desenvolvimento)

Para trabalhar na API basta uma réplica. O Compose arranca também os 3 ZooKeeper:

```bash
docker compose up -d --build shard0-r1   # API em http://localhost:8001 (leituras de contas pares;
                                         # escritas dão 503: falta um backup vivo)
docker compose watch shard0-r1           # reconstrói ao gravar ficheiros em src/ (Ctrl+C para sair)
```

## Testes

```bash
scripts/mvn.sh test                    # bash / Git Bash
scripts/mvn.sh test -Dtest=NomeDoTeste # uma classe de testes
scripts/mvn.sh verify                  # compilar e testar
```

No PowerShell usa-se `scripts\mvn.ps1` com os mesmos argumentos. Se o PowerShell recusar
correr o script:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\mvn.ps1 test
```

Com Java 21 e Maven instalados também se pode usar `mvn verify` diretamente.

## API REST

| Operação | Pedido | Resultado |
|---|---|---|
| Comprar | `POST /users/{id}/buy` | Debita o saldo e adiciona ações à carteira |
| Vender | `POST /users/{id}/sell` | Retira ações da carteira e credita o saldo |
| Carteira | `GET /users/{id}/portfolio` | Saldo e quantidade de cada ação |
| Histórico | `GET /users/{id}/trades` | Compras e vendas confirmadas |

As escritas recebem `symbol`, `quantity` e um `requestId` único por conta.

**Respostas 503 (`SHARD_UNAVAILABLE`):** um 503 não diz se a operação teve efeito. Pode ter sido
recusada logo, ou o primary pode tê-la executado depois de um timeout. O cliente repete-a sempre
com o mesmo `requestId`, na mesma réplica ou noutra: se não foi executada, é executada agora; se
já foi, recebe o resultado guardado, sem segundo efeito (I6).

## Cenários de falha

As falhas são provocadas à mão. As réplicas não reiniciam sozinhas.

```bash
scripts/falhas.sh matar shard0-r1      # crash (SIGKILL)
scripts/falhas.sh reiniciar shard0-r1  # volta a arrancar com o mesmo volume
scripts/falhas.sh isolar shard0-r1     # desliga da rede (partição)
scripts/falhas.sh religar shard0-r1
```

`scripts/falhas.sh` sem argumentos lista todas as ações. Os cenários de demonstração e as
invariantes estão em [`docs/invariants.md`](docs/invariants.md).

## Demonstração da coordenação ZooKeeper

Este cenário demonstra o registo das réplicas, o primary inicial e a eleição depois de o primary
morrer. Corre os comandos no PowerShell, na pasta do projeto. Este cenário começa com logs vazios.
As compras e vendas só são aceites quando o primary tem pelo menos um backup vivo e em dia.
O cenário demonstra o desempate entre logs iguais.

Se quiseres começar do zero, remove os contentores e volumes antigos e arranca o sistema. **Este
passo apaga os dados persistidos das réplicas e do ZooKeeper.** Se quiseres manter os dados, salta
as duas primeiras linhas; contudo, dados ZooKeeper criados por versões anteriores podem não ter
o znode `leader-ready` necessário por esta versão.

```powershell
docker compose down -v
docker compose up -d --build
docker compose ps -a
```

Confirma que os três servidores ZooKeeper estão ativos e que formam um ensemble:

```powershell
docker compose exec zk1 zkServer.sh status
docker compose exec zk2 zkServer.sh status
docker compose exec zk3 zkServer.sh status
```

Abre o cliente ZooKeeper no `zk1`:

```powershell
docker compose exec zk1 zkCli.sh -server localhost:2181
```

No prompt `[zk: localhost:2181(CONNECTED) ...]`, executa estes comandos um de cada vez:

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

No primeiro arranque, espera encontrar as réplicas `[1, 2, 3]`, o endereço
`http://shard0-r1:8080`, o primary `1:1`, a época `1` e a prontidão `1:true`. Os candidatos devem
ser `[1, 2, 3]`; os seus dados começam pelo identificador e pela sequência do log (`0`), seguidos
pelos hashes cumulativos. `quit` fecha apenas o cliente ZooKeeper.

Agora mata o primary 1 do shard 0. Espera 15 segundos para a sessão expirar:

```powershell
docker compose kill -s SIGKILL shard0-r1
Start-Sleep -Seconds 15
```

Consulta novamente o primary e a época:

```powershell
docker compose exec zk1 zkCli.sh -server localhost:2181
```

No prompt do ZooKeeper:

```text
ls /tfd/replicas/0
get /tfd/shards/0/leader
get /tfd/shards/0/epoch
get /tfd/shards/0/leader-ready
quit
```

O esperado é primary `2:2`, época `2` e prontidão `2:true`: com logs iguais, a réplica 2 ganhou
porque tem o identificador mais baixo. A réplica 1 deve ter desaparecido de `/tfd/replicas/0`.
Confirma a leitura encaminhada através da réplica 3 e consulta os logs da eleição:

```powershell
curl.exe -i http://localhost:8003/users/42/portfolio
docker compose logs --since 2m shard0-r2 shard0-r3
```

A leitura deve devolver a carteira e os logs devem indicar a eleição da réplica 2. A réplica 1
pode voltar como backup; não retoma automaticamente a liderança:

```powershell
docker compose start shard0-r1
Start-Sleep -Seconds 5
docker compose exec zk1 zkCli.sh -server localhost:2181
```

No cliente ZooKeeper, volta a consultar `/tfd/shards/0/leader` e `/tfd/shards/0/epoch`:

```text
get /tfd/shards/0/leader
get /tfd/shards/0/epoch
quit
```

O valor deve continuar `2:2` e a época `2`; a réplica 1 voltar não lhe devolve a liderança.
Para parar os serviços no fim da demonstração, mantendo os volumes:

```powershell
docker compose down
```

Se os logs forem diferentes mas compatíveis (um é prefixo do outro), vence o mais completo. Se
tiverem o mesmo conteúdo, vence o identificador mais baixo. Se divergirem, a eleição não avança.
Quando o vencedor tem entradas que faltam ao outro backup, a prontidão fica `false` e o serviço
responde 503 até haver sincronização. Essa regra é verificada pelos testes automatizados; um
cenário Compose com logs diferentes ainda não foi preparado. Para limpar o estado e repetir o cenário, usa `docker compose down -v` (apaga
os volumes).

## Mais informação

- [`CONTRIBUTING.md`](CONTRIBUTING.md): como trabalhar com branches e juntar à `main`.
- [`docs/invariants.md`](docs/invariants.md): propriedades que o sistema tem de garantir.
- [`docs/replicacao.md`](docs/replicacao.md): como funcionam a replicação, o detetor de falhas e as épocas.
- [`AGENTS.md`](AGENTS.md): arquitetura e regras para agentes de IA.
