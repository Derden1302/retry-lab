# Retrying POST /orders

What happens when the server saves an order but the client never receives
the reply? This Java 17 example drops the first reply immediately after the
write. Retrying with the same `Idempotency-Key` and payload returns the
original status and order ID. Changing the quantity under that key returns
`409`.

## Run the demo

Run from this directory with a JDK 17 installation. No dependencies or build
step are required.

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

## Run the checks

```sh
java RetryLab.java test
```

The five checks cover a lost reply, a conflicting payload, a fresh key,
16 concurrent identical requests and 16 concurrent requests split evenly
between two quantities. In the last case, either quantity can win. All eight
matching requests must receive the same order ID, and the other eight must
receive `409`. A failed check exits with a nonzero status.

## Scope

The in-memory map stores one order and its reply per key. Java record equality
compares the SKU and quantity. The example assumes valid inputs and a single
client identity. It makes no network requests or payments.

The timeout is simulated. The concurrency checks exercise one JVM and do
not measure throughput. A restart loses all keys. Multiple servers would
need shared durable storage and an atomic way to save both the order and
its replay result.
