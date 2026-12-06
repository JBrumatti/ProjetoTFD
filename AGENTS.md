# Instruções para agentes

Projeto académico de Tolerância a Faltas Distribuída (2026/27), Grupo 5.
Simulador de compra e venda de ações sobre uma base de dados particionada e
replicada. Responde sempre em português.

## Antes de qualquer alteração

- **Lê `docs/invariants.md`** antes de alterar comunicação, FIFO-URB, replicação,
  failover, encaminhamento, armazenamento ou idempotência.
- Se o pedido entrar em conflito com uma invariante, **para e explica o conflito**.
  Não o contornes nem enfraqueças a invariante.
- Se o desenho não define algo (ver "Questões em aberto" em `docs/invariants.md`),
  **não inventes uma solução**: pergunta, ou propõe opções e deixa a decisão ao grupo.

## Skills do projeto

Estão em `.claude/skills/` (Claude Code) e `.agents/skills/` (Codex), com o mesmo conteúdo.
Usa-as sem esperar que o pedido as mencione:

| Skill | Quando usar |
|---|---|
| `fifo-urb` | Comunicação, canais, URB, FIFO, ou perguntas sobre estes protocolos |
| `durable-replication` | Replicação, persistência, recuperação, failover, épocas, ZooKeeper, `requestId` |
| `invariants-review` | Rever código, um diff ou um PR, e antes de dar por terminada uma alteração ao protocolo |

Skills genéricas copiadas do [ECC](https://github.com/affaan-m/ECC) (licença MIT, ficheiro
`LICENSE` em cada pasta):

| Skill | Quando usar |
|---|---|
| `springboot-patterns` | API REST, controllers, serviços, tratamento de erros |
| `springboot-tdd` | Escrever testes (JUnit 5, Mockito, MockMvc) |
| `java-coding-standards` | Estilo e convenções de Java |
| `api-design` | Códigos HTTP e formato das respostas de erro da API REST |
| `docker-patterns` | Rever ou alterar o `Dockerfile` e o `docker-compose.yml` |

### Quando as skills do ECC entram em conflito com o projeto

As skills do ECC são genéricas e não foram escritas para sistemas replicados. Prevalecem
sempre as regras deste ficheiro, `docs/invariants.md` e as skills do projeto. Em especial:

- **Nada de cache** (`@Cacheable`) sobre saldos, posições ou histórico. Uma cache numa
  réplica pode devolver estado antigo depois de um failover.
- **Nada de `@Async`** nem de outras threads no caminho de replicação. A ordem das escritas
  tem de ser a ordem FIFO do primary (I3, I4).
- **Os retries com backoff** servem para pedidos ao exterior. Não substituem a retransmissão
  dos canais nem tratam um timeout como prova de falha.
- **Armazenamento local por réplica**, como está no desenho. Não introduzir uma base de dados
  partilhada (Postgres, Redis, etc.). Os exemplos com Testcontainers usam-se só se o
  armazenamento escolhido o justificar.
- **A cobertura de 80%** é uma referência, não um requisito. Os testes de cenários de falha
  são mais importantes do que a percentagem.
- **A API REST é a da tabela acima** (`/users/{id}/buy`, etc.). Não mudar os caminhos nem
  acrescentar versões, paginação ou rate limiting por causa da `api-design`. A idempotência
  faz-se com o `requestId` do pedido, não com um cabeçalho `Idempotency-Key`.
- **Um 503 (shard indisponível) não prova que o primary falhou**: o cliente pode repetir com
  o mesmo `requestId`.
- **Sem reinício automático das réplicas** (`restart: always` ou `unless-stopped`). As falhas
  são provocadas e recuperadas à mão nas demonstrações (`scripts/falhas.sh`).
- **Um volume por réplica**, nunca partilhado entre réplicas. A porta de replicação não é
  exposta ao host.
- As skills do ECC são copiadas sem alterações, para se poderem atualizar. Não as editem: as
  adaptações ao projeto ficam neste ficheiro.

Ao alterar uma skill, altera a cópia nas duas pastas.

## Arquitetura (resumo)

- **Stack:** Java, Spring Boot, Docker Compose. Armazenamento local por réplica.
  ZooKeeper com 3 instâncias.
- **Dados:** contas pré-carregadas, dinheiro fictício, catálogo de ações com preços
  fixos. Cada compra ou venda afeta uma única conta.
- **Sharding:** 2 shards, `shardId = userId mod 2`. Cada shard tem 3 réplicas
  (1 primary + 2 backups), cada uma num processo separado com o seu volume.
- **Encaminhamento:** calcula o shard e consulta o ZooKeeper para encontrar o primary.
  Atualiza a rota após uma mudança de liderança.

### API REST

| Operação | Pedido | Resultado |
|---|---|---|
| Comprar | `POST /users/{id}/buy` | Debita o saldo e adiciona ações à carteira |
| Vender | `POST /users/{id}/sell` | Retira ações da carteira e credita o saldo |
| Carteira | `GET /users/{id}/portfolio` | Saldo e quantidade de cada ação |
| Histórico | `GET /users/{id}/trades` | Compras e vendas confirmadas |

As escritas recebem `symbol`, `quantity` e um `requestId` único por conta. Uma escrita
bem-sucedida devolve o identificador da operação, o preço aplicado e o saldo resultante.

### Módulos

| Módulo | Responsabilidade |
|---|---|
| Comunicação | Canais TCP ponto a ponto entre réplicas, com retransmissão e deduplicação |
| FIFO-URB | Dissemina as entradas do log dentro do shard (algoritmo das aulas) |
| Coordenação e deteção | Sessões ZooKeeper, publicação da liderança, épocas |
| Replicação e recuperação | Ordena escritas, troca entradas do log, sincroniza réplicas |
| Armazenamento e aplicação | Persiste log, estado e resultados por `requestId`; valida e executa operações |
| Encaminhamento | Calcula o shard e resolve o primary |

## Regras de implementação

- **Não alteres a arquitetura** sem decisão explícita do grupo.
- **Não substituas o FIFO-URB** por outro protocolo (Raft, Paxos, ZAB, Kafka, etc.)
  nem uses bibliotecas que resolvam a replicação ou o consenso.
- O **ZooKeeper serve só para coordenação** (liderança, épocas, descoberta do primary).
  Não é usado para replicar os dados das contas.
- Não confundas **entregue** (pelo URB), **persistido** (gravado em disco) e
  **confirmado** (resposta enviada ao cliente). São acontecimentos diferentes.
- Um **timeout não prova que um processo falhou**: pode ser só um atraso.
- Alterações ao protocolo vêm acompanhadas de testes, incluindo cenários de falha.
- Ao concluir uma alteração que toque nas invariantes, indica **quais** estão em jogo
  (pelo identificador, ex.: `I5`) e como o código as respeita.
- **Git** (ver `CONTRIBUTING.md`):
  - Cada tarefa numa **branch separada**, nunca diretamente na `main`.
  - **Antes de começar**, verifica que a branch está em dia com a `main` (`git pull` na
    `main` e `git merge main` na branch).
  - **No fim**, se compilar e os testes passarem, junta a branch à `main`. Se houver erros,
    não juntes: corrige-os ou explica-os.
  - Não faças push sem pedido explícito.

## Perguntas sobre o projeto

Responde com base neste ficheiro, em `docs/` e no código. Se a resposta não estiver
definida no desenho, diz isso claramente em vez de supor.
