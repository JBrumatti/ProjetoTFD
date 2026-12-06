# Como trabalhar no repositório

**Ninguém faz commit nem push diretamente na `main`.** Todo o trabalho entra por uma
branch própria e um pull request (PR) revisto por outra pessoa do grupo. A `main` está
protegida no GitHub e o hook local (ver abaixo) bloqueia o erro antes de chegar lá.

## Configuração inicial (uma vez por clone)

```bash
git clone https://github.com/JBrumatti/ProjetoTFD.git
cd ProjetoTFD
git config core.hooksPath .githooks
```

O último comando ativa os hooks de `.githooks/`, que recusam commits e pushes na `main`.

## Fluxo de trabalho

1. **Partir da `main` atualizada**
   ```bash
   git switch main
   git pull
   ```
2. **Criar uma branch para a tarefa**
   ```bash
   git switch -c feat/urb-retransmissao
   ```
3. **Fazer commits pequenos**, cada um com uma mudança coerente (ver mensagens abaixo).
4. **Manter a branch em dia** com a `main`, sobretudo antes de abrir o PR:
   ```bash
   git fetch origin
   git rebase origin/main
   ```
5. **Enviar a branch e abrir o PR** para a `main`:
   ```bash
   git push -u origin feat/urb-retransmissao
   ```
   No GitHub, preencher o template do PR (incluindo as invariantes em jogo).
6. **Revisão:** pelo menos **uma aprovação** de outra pessoa e o CI (`build`) verde. Se
   houver novos commits depois da aprovação, a aprovação tem de ser renovada.
7. **Merge com squash** no GitHub e apagar a branch. Depois, localmente:
   ```bash
   git switch main
   git pull
   git branch -d feat/urb-retransmissao
   ```

Uma branch = uma tarefa. Branches curtas (poucos dias) evitam conflitos difíceis.

## Nomes das branches

`<tipo>/<descricao-curta-com-hifens>`, em minúsculas e sem acentos.

| Tipo | Quando |
|---|---|
| `feat/` | Funcionalidade nova (ex.: `feat/api-comprar`, `feat/fifo-urb`) |
| `fix/` | Correção de um erro (ex.: `fix/epoca-mensagens-atrasadas`) |
| `test/` | Só testes (ex.: `test/failover-antes-replicacao`) |
| `docs/` | Documentação e relatório |
| `refactor/` | Reorganizar código sem mudar o comportamento |
| `chore/` | Build, Docker, CI, configuração |

## Mensagens de commit

Formato [Conventional Commits](https://www.conventionalcommits.org/), em português:

```
<tipo>(<módulo>): <resumo no imperativo, até ~70 caracteres>

<opcional: porquê, e que invariantes estão em jogo (ex.: I5, I12)>
```

Exemplos:

```
feat(urb): entregar só após 2 de 3 réplicas terem recebido
fix(replication): rejeitar mensagens de época anterior (I10)
test(storage): repetir requestId devolve o resultado guardado
```

Os módulos são os pacotes de `src/main/java/pt/tfd/`: `api`, `routing`, `communication`,
`urb`, `coordination`, `replication`, `storage`. Para o resto usar `docker`, `ci`, `docs`.

## Antes de pedir revisão

- `mvn verify` passa (ou o CI está verde).
- Alterações ao protocolo (comunicação, FIFO-URB, replicação, failover, armazenamento,
  encaminhamento, idempotência) seguem `docs/invariants.md`, trazem testes de cenários de
  falha e indicam no PR as invariantes em jogo.
- Nada de segredos, dados locais (`data/`) nem `target/` no commit.

## Ao rever um PR

- Confirmar que o código respeita as invariantes indicadas e procurar execuções com falhas
  (crash, reinício, atraso, mensagem duplicada ou de época antiga) que as quebrem.
- Pedir alterações em vez de aprovar com dúvidas. Resolver todas as conversas antes do merge.
