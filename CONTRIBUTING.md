# Como trabalhar no repositório

## 1. Cada tarefa numa branch separada

Não se trabalha diretamente na `main`. Cada tarefa tem a sua branch:

```bash
git switch -c nome-da-tarefa
```

## 2. Antes de começar, pôr-se em dia com a `main`

Antes de começar (e ao retomar uma tarefa), confirmar que a branch tem tudo o que já está
na `main`:

```bash
git switch main
git pull
git switch nome-da-tarefa
git merge main
```

Numa branch nova, criada logo a seguir ao `git pull`, o último passo não é preciso. Se o
`git merge main` der conflitos, resolvê-los antes de continuar.

## 3. No fim, juntar à `main` se não houver erros

Quando a tarefa estiver pronta, confirmar que compila e que os testes passam:

```bash
mvn verify            # ou, sem Java nem Maven instalados: scripts/mvn.sh verify
```

## Correr e testar sem Java nem Maven instalados

Só é preciso o Docker. Os scripts `scripts/mvn.sh` (bash / Git Bash) e `scripts\mvn.ps1`
(PowerShell) correm o Maven num contentor:

```bash
scripts/mvn.sh test                    # todos os testes
scripts/mvn.sh test -Dtest=NomeDoTeste # uma classe
```

Para trabalhar na API basta uma réplica (o Compose arranca também os 3 ZooKeeper):

```bash
docker compose up -d --build shard0-r1   # API em http://localhost:8001
docker compose watch shard0-r1           # reconstrói ao gravar ficheiros em src/
```

O Swagger UI fica em <http://localhost:8001/swagger-ui.html>. Para o sistema completo
(6 réplicas): `docker compose up -d --build`.

Se não houver erros, juntar à `main` e enviar:

```bash
git switch main
git pull
git merge nome-da-tarefa
git push
git branch -d nome-da-tarefa
```

Se houver erros, corrigi-los na branch antes de juntar.
