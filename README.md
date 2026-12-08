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
| ZooKeeper: `zk1`, `zk2`, `zk3` | 2181, 2182, 2183 |

Cada réplica expõe:

- a API REST em `http://localhost:<porta>`;
- o Swagger UI em `http://localhost:<porta>/swagger-ui.html`;
- o estado em `http://localhost:<porta>/actuator/health`.

Qualquer réplica aceita pedidos de qualquer conta (Active-Active): se não for o primary do
shard da conta, reencaminha o pedido para ele e devolve a resposta dele. Se o primary não
responder, devolve 503 e o pedido pode ser repetido noutra réplica com o mesmo `requestId`.
Por agora o primary de cada shard é fixo (a réplica 1, ver `PRIMARIES` no `docker-compose.yml`).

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

**Estado atual:** o transporte e os seus testes estão implementados, mas ainda não estão
ligados à aplicação nem à camada FIFO-URB. Assim, as réplicas do Compose ainda não trocam
mensagens da aplicação através deste canal. A deduplicação também é mantida em memória;
uma réplica reiniciada precisa de sincronizar o estado antes de voltar a participar.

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
docker compose up -d --build shard0-r1   # API em http://localhost:8001 (contas pares;
                                         # as ímpares dão 503 sem o shard1-r1)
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

## Mais informação

- [`CONTRIBUTING.md`](CONTRIBUTING.md): como trabalhar com branches e juntar à `main`.
- [`docs/invariants.md`](docs/invariants.md): propriedades que o sistema tem de garantir.
- [`AGENTS.md`](AGENTS.md): arquitetura e regras para agentes de IA.
