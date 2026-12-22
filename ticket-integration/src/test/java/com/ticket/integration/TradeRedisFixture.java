package com.ticket.integration;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;

import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** 六个独立进程共享回环地址，Redis 报告的地址和宿主 JVM 看到的地址一致。 */
final class TradeRedisFixture implements AutoCloseable {
    private final Network network = Network.newNetwork();
    private final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withNetwork(network);
    private final List<Integer> ports = new ArrayList<>();

    TradeRedisFixture() throws Exception {
        var sockets = new ArrayList<ServerSocket>();
        try {
            for (int i = 0; i < 6; i++) {
                var socket = new ServerSocket(0);
                sockets.add(socket);
                ports.add(socket.getLocalPort());
            }
        } finally {
            for (var socket : sockets) {
                socket.close();
            }
        }
        var bindings = ports.stream().map(port ->
                new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", port), ExposedPort.tcp(port))).toList();
        String script = """
                set -eu
                master=%d
                redis-server --daemonize yes --port $master --dir /tmp --dbfilename master.rdb --protected-mode no
                for p in %d %d; do
                  redis-server --daemonize yes --port $p --dir /tmp --dbfilename $p.rdb --protected-mode no --replicaof 127.0.0.1 $master
                done
                for p in %d %d %d; do
                  cat > /tmp/$p.conf <<EOF
                port $p
                protected-mode no
                daemonize yes
                sentinel monitor trade-test 127.0.0.1 $master 2
                sentinel down-after-milliseconds trade-test 5000
                sentinel failover-timeout trade-test 30000
                EOF
                  redis-server /tmp/$p.conf --sentinel
                done
                until redis-cli -p $master info replication | grep -q 'slave1:.*state=online'; do sleep 1; done
                echo ready-for-trade
                exec sleep 3600
                """.formatted(ports.toArray());
        try {
            redis.withExposedPorts(ports.toArray(Integer[]::new)).
                    withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(bindings)).
                    withCommand("sh", "-c", script).
                    waitingFor(Wait.forLogMessage(".*ready-for-trade.*", 1)).
                    start();
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    List<String> arguments() {
        return List.of("--spring.data.redis.sentinel.master=trade-test",
                "--spring.data.redis.sentinel.nodes=127.0.0.1:%d,127.0.0.1:%d,127.0.0.1:%d".
                        formatted(ports.get(3), ports.get(4), ports.get(5)),
                "--spring.data.redis.timeout=750ms", "--spring.data.redis.connect-timeout=750ms");
    }

    private static final String TEST_SEAT = "ticket:order:seat-hold:{62001}:test-seat";

    void occupyTestSeat() throws Exception {
        var result = redis.execInContainer("redis-cli", "-p", ports.getFirst().toString(),
                "SET", TEST_SEAT, "other", "EX", "15");
        if (!"OK".equals(result.getStdout().trim())) {
            throw new IllegalStateException("Could not create test hold");
        }
    }

    void releaseTestSeat() throws Exception {
        var result = redis.execInContainer("redis-cli", "-p", ports.getFirst().toString(), "DEL", TEST_SEAT);
        if (!"1".equals(result.getStdout().trim())) {
            throw new IllegalStateException("Could not release test hold");
        }
    }

    void stopPrimary() throws Exception {
        var result = redis.execInContainer("redis-cli", "-p", ports.getFirst().toString(), "shutdown", "nosave");
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("Redis shutdown failed");
        }
    }

    void awaitPromotion() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (System.nanoTime() < deadline) {
            var result = redis.execInContainer("redis-cli", "-p", ports.get(3).toString(),
                    "sentinel", "get-master-addr-by-name", "trade-test");
            if (ports.subList(1, 3).stream().anyMatch(p -> result.getStdout().trim().endsWith(p.toString()))) {
                return;
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("Redis primary was not replaced");
    }

    @Override
    public void close() {
        try {
            redis.close();
        } finally {
            network.close();
        }
    }
}
