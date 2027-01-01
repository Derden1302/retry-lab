import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class RetryLab {
    record Payload(String sku, int quantity) {}
    record Reply(int status, String body) {}
    record Order(Payload payload, Reply reply) {}

    static final class Orders {
        private final ConcurrentHashMap<String, Order> orders = new ConcurrentHashMap<>();
        private final AtomicInteger writes = new AtomicInteger();

        Reply post(String key, Payload payload) {
            // This map is the entire order store. Creation is atomic per Idempotency-Key.
            Order order = orders.computeIfAbsent(key, ignored ->
                new Order(payload, new Reply(201, "order-" + writes.incrementAndGet())));
            if (!order.payload().equals(payload)) {
                return new Reply(409, "key already used with a different payload");
            }
            return order.reply();
        }

        int created() {
            return writes.get();
        }
    }

    static Reply send(Orders orders, String key, Payload payload, boolean loseReply)
            throws SocketTimeoutException {
        Reply reply = orders.post(key, payload);
        // The server has finished. Only the client experiences the failure.
        if (loseReply) {
            throw new SocketTimeoutException("timeout after commit");
        }
        return reply;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("test")) {
            Checks.run();
            return;
        }
        if (args.length != 0) {
            throw new IllegalArgumentException("Usage: java RetryLab.java [test]");
        }

        var orders = new Orders();
        var item = new Payload("NOTEBOOK", 1);
        System.out.println("POST /orders  Idempotency-Key: demo-1");
        try {
            send(orders, "demo-1", item, true);
        } catch (SocketTimeoutException e) {
            System.out.println("First attempt: " + e.getMessage());
        }
        Reply retry = send(orders, "demo-1", item, false);
        System.out.println("Same payload:  " + retry.status() + " " + retry.body());
        Reply conflict = send(orders, "demo-1", new Payload("NOTEBOOK", 2), false);
        System.out.println("Changed qty:   " + conflict.status() + " " + conflict.body());
        System.out.println("Orders created: " + orders.created());
    }

    static final class Checks {
        private static final Payload ONE = new Payload("NOTEBOOK", 1);
        private static final Payload TWO = new Payload("NOTEBOOK", 2);
        private static final int CLIENTS = 16;

        static void run() throws Exception {
            var orders = new Orders();
            try {
                send(orders, "a", ONE, true);
                throw new AssertionError("Expected the first reply to be lost");
            } catch (SocketTimeoutException expected) {
                check(orders.created() == 1, "Order must exist before retry");
            }
            Reply original = send(orders, "a", new Payload("NOTEBOOK", 1), false);
            check(original.equals(new Reply(201, "order-1")) && orders.created() == 1,
                    "Retry after timeout must return the original order");
            System.out.println("PASS  Retry after a lost reply");

            check(orders.post("a", TWO).status() == 409, "Expected a payload conflict");
            check(orders.post("a", ONE).equals(original) && orders.created() == 1,
                    "Conflict must preserve the original order");
            System.out.println("PASS  Changed payload returns 409 and preserves the order");

            check(orders.post("b", ONE).equals(new Reply(201, "order-2"))
                    && orders.created() == 2, "Distinct keys must create distinct orders");
            System.out.println("PASS  Same payload with a new key");

            race(false);
            race(true);
        }

        private static void race(boolean mixedPayloads) throws Exception {
            var orders = new Orders();
            var start = new CyclicBarrier(CLIENTS);
            var pool = Executors.newFixedThreadPool(CLIENTS);
            List<Future<Reply>> replies = new ArrayList<>();
            try {
                List<Payload> requests = new ArrayList<>();
                for (int i = 0; i < CLIENTS; i++) {
                    Payload payload = mixedPayloads && i % 2 == 1 ? TWO : ONE;
                    requests.add(payload);
                    replies.add(pool.submit(() -> {
                        start.await(5, TimeUnit.SECONDS);
                        return orders.post("shared", payload);
                    }));
                }

                // In the mixed case either payload can win the race.
                Reply created = new Reply(201, "order-1");
                Reply first = replies.get(0).get(5, TimeUnit.SECONDS);
                Payload winner = first.equals(created) ? ONE : TWO;
                for (int i = 0; i < CLIENTS; i++) {
                    Reply reply = replies.get(i).get(5, TimeUnit.SECONDS);
                    boolean matches = requests.get(i).equals(winner);
                    check(matches ? reply.equals(created) : reply.status() == 409,
                            "Unexpected reply for client " + i + ": " + reply);
                }
                check(orders.created() == 1, "Concurrent requests created duplicate orders");
                check(orders.post("shared", winner).equals(created) && orders.created() == 1,
                        "A later retry must still return the winning order");
                System.out.println("PASS  " + CLIENTS + " concurrent requests, "
                        + (mixedPayloads ? "two competing payloads" : "one payload"));
            } finally {
                pool.shutdownNow();
            }
        }

        private static void check(boolean passed, String failure) {
            if (!passed) throw new AssertionError(failure);
        }
    }
}
