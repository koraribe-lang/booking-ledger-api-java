# Booking Ledger API

![Booking Ledger API — Java 21 and Spring Boot](docs/images/cover.jpg)

Uma API de reservas em Java 21 e Spring Boot para investigar um problema concreto: repetir uma requisição não deve consumir estoque duas vezes, e chamadas simultâneas não podem vender a última unidade para duas pessoas.

Os exemplos usam salas, mesas e hóspedes fictícios. [README completo em inglês, com comandos e contrato](README.md).

## Primeiro, faça uma mudança pequena de verdade

Em `BookingLedger.java`, altere a capacidade de `demo-room` de 2 para 3. Execute:

```bash
mvn test -Dtest=BookingLedgerTest#concurrentUniqueRequestsCannotOversell
```

O teste deve falhar: ele espera duas reservas aceitas. Ajuste esse teste para três sucessos, treze conflitos e estoque `(3, 3, 0)`. Rode novamente e explique por que o resultado mudou. Os demais testes e o script HTTP assumem capacidade 2; restaure a alteração antes da suíte completa ou atualize todas essas expectativas com cuidado. Esse exercício é uma sugestão, não algo que Karine já declarou ter feito.

## Executar e verificar

Requer JDK 21 e Maven 3.6.3+. Na raiz do repositório:

```bash
mvn --batch-mode --no-transfer-progress verify
java -jar target/booking-ledger-0.1.0.jar --server.address=127.0.0.1
```

Em outro terminal, com o servidor sem reservas ativas:

```bash
python3 examples/race_demo.py
```

O script usa só a biblioteca padrão do Python. Deve mostrar uma criação e quinze replays para a mesma chave; duas criações e quatorze `SOLD_OUT` para chaves distintas; uma criação e um `IDEMPOTENCY_MISMATCH` para a mesma chave com dados diferentes. Cancela suas próprias reservas ao final de cada etapa. A suíte atual tem 30 execuções de teste, incluindo concorrência com barreiras e servidor Spring Boot em porta aleatória.

## O que vale discutir

Um único lock protege a consulta de disponibilidade, a reserva, o estoque e o registro da chave. É simples de explicar, mas também serializa operações de recursos diferentes. Cancelar devolve as unidades uma única vez; repetir a chave original depois disso retorna a reserva cancelada, sem recriá-la. Erros não vinculam a chave; sucessos vinculam até o processo reiniciar.

Tudo fica em memória e desaparece ao reiniciar. Não há autenticação, banco de dados, múltiplas instâncias coordenadas, datas de hospedagem, pagamentos ou durabilidade. Os mapas crescem sem expiração. Não exponha publicamente e não use dados reais. A versão com banco exigiria transação e restrições de unicidade; ela não foi implementada. Ainda não há licença.

Na entrevista, mostre primeiro a repetição com `curl`, depois a corrida e o teste correspondente. Explique o lock e o que faltaria para preservar as mesmas garantias em duas instâncias. É mais útil do que apresentar o projeto como um sistema completo.
