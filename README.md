# What if the order went through?

Drop the reply **after** saving the order, then retry the same POST.
The bit worth checking is how many orders exist at the end.

```sh
java RetryLab.java
```

```text
POST /orders  Idempotency-Key: demo-1
First attempt: timeout after commit
Same payload:  201 order-1
Changed qty:   409 key already used with a different payload
Orders created: 1
```

Try `java RetryLab.java test` (JDK 17). The last test starts 16 clients on a
barrier. Half ask for one notebook, half ask for two. They all use the same
key. Either group can win. Eight clients should get the same order ID and
the other eight should get 409.

The 'server' here is a ConcurrentHashMap in one JVM. No HTTP, no database.
A restart forgets the keys. A real service needs to store the order and
its replay result together so another instance can safely handle the retry.
