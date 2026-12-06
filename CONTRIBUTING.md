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
mvn verify            # ou, sem Maven instalado: docker compose build
```

Se não houver erros, juntar à `main` e enviar:

```bash
git switch main
git pull
git merge nome-da-tarefa
git push
git branch -d nome-da-tarefa
```

Se houver erros, corrigi-los na branch antes de juntar.
