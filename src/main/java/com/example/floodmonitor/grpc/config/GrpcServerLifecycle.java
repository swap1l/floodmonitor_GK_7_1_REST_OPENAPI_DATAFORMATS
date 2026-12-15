package com.example.floodmonitor.grpc.config;

import com.example.floodmonitor.grpc.error.GrpcExceptionInterceptor;
import com.example.floodmonitor.grpc.service.FloodMonitorGrpcService;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "grpc.server.enabled", havingValue = "true", matchIfMissing = true)
public class GrpcServerLifecycle implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(GrpcServerLifecycle.class);

    private final FloodMonitorGrpcService grpcService;
    private final String address;
    private final int port;
    private Server server;

    public GrpcServerLifecycle(FloodMonitorGrpcService grpcService,
                               @Value("${grpc.server.address:0.0.0.0}") String address,
                               @Value("${grpc.server.port:9090}") int port) {
        this.grpcService = grpcService;
        this.address = address;
        this.port = port;
    }

    @Override
    public void start() {
        try {
            server = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
                    .addService(grpcService)
                    .intercept(new GrpcExceptionInterceptor())
                    .build()
                    .start();
            log.info("gRPC-Server gestartet auf {}:{}", address, server.getPort());
        } catch (IOException e) {
            throw new IllegalStateException("gRPC-Server konnte nicht auf Port " + port + " gestartet werden", e);
        }
    }

    @Override
    public void stop() {
        if (server != null) {
            server.shutdown();
            try {
                if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                    server.shutdownNow();
                }
            } catch (InterruptedException e) {
                server.shutdownNow();
                Thread.currentThread().interrupt();
            }
            server = null;
        }
    }

    @Override
    public boolean isRunning() {
        return server != null && !server.isShutdown();
    }
}
