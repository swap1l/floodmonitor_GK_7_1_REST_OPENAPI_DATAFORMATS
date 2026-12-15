package com.example.floodmonitor.grpc.stream;

import com.example.floodmonitor.grpc.mapper.ProtoMapper;
import com.example.floodmonitor.grpc.proto.Measurement;
import com.example.floodmonitor.model.WarningLevel;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Verwaltet aktive gRPC-Streaming-Abonnements mit begrenzter Warteschlange pro Client
 * und serialisierter Auslieferung an jeden ResponseObserver.
 */
@Component
public class MeasurementSubscriptionManager {

    static final int DEFAULT_QUEUE_CAPACITY = 64;

    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private final ExecutorService deliveryExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "grpc-stream-delivery");
        t.setDaemon(true);
        return t;
    });

    public void register(String stationId, WarningLevel warningLevelFilter,
                         ServerCallStreamObserver<Measurement> observer) {
        register(stationId, warningLevelFilter, observer, DEFAULT_QUEUE_CAPACITY);
    }

    void register(String stationId, WarningLevel warningLevelFilter,
                  ServerCallStreamObserver<Measurement> observer, int queueCapacity) {
        Subscriber subscriber = new Subscriber(stationId, warningLevelFilter, observer, queueCapacity);
        observer.setOnCancelHandler(() -> unregister(subscriber));
        Context.current().addListener(ctx -> unregister(subscriber), Runnable::run);
        subscribers.add(subscriber);
    }

    public void publish(com.example.floodmonitor.model.Measurement measurement) {
        if (subscribers.isEmpty()) {
            return;
        }
        Measurement proto = ProtoMapper.toProtoMeasurement(measurement);
        for (Subscriber subscriber : subscribers) {
            if (subscriber.matches(measurement)) {
                subscriber.enqueue(proto);
            }
        }
    }

    public int activeCount() {
        return subscribers.size();
    }

    private void unregister(Subscriber subscriber) {
        subscribers.remove(subscriber);
        subscriber.close();
    }

    @PreDestroy
    public void shutdown() {
        for (Subscriber subscriber : subscribers) {
            subscriber.complete();
        }
        subscribers.clear();
        deliveryExecutor.shutdownNow();
    }

    private final class Subscriber {
        private final String stationId;
        private final WarningLevel warningLevelFilter;
        private final ServerCallStreamObserver<Measurement> observer;
        private final BlockingQueue<Measurement> queue;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicBoolean draining = new AtomicBoolean(false);

        Subscriber(String stationId, WarningLevel warningLevelFilter,
                   ServerCallStreamObserver<Measurement> observer, int queueCapacity) {
            this.stationId = stationId;
            this.warningLevelFilter = warningLevelFilter;
            this.observer = observer;
            this.queue = new ArrayBlockingQueue<>(queueCapacity);
        }

        boolean matches(com.example.floodmonitor.model.Measurement measurement) {
            if (!stationId.equals(measurement.getStationId())) {
                return false;
            }
            return warningLevelFilter == null || warningLevelFilter == measurement.getWarningLevel();
        }

        void enqueue(Measurement proto) {
            if (closed.get()) {
                return;
            }
            if (!queue.offer(proto)) {
                fail(Status.RESOURCE_EXHAUSTED
                        .withDescription("Client zu langsam, Warteschlange voll")
                        .asRuntimeException());
                return;
            }
            scheduleDrain();
        }

        void close() {
            closed.set(true);
            queue.clear();
        }

        void complete() {
            if (closed.compareAndSet(false, true)) {
                queue.clear();
                synchronized (observer) {
                    if (!observer.isCancelled()) {
                        observer.onCompleted();
                    }
                }
            }
        }

        void fail(Throwable error) {
            if (closed.compareAndSet(false, true)) {
                subscribers.remove(this);
                queue.clear();
                synchronized (observer) {
                    if (!observer.isCancelled()) {
                        observer.onError(error);
                    }
                }
            }
        }

        private void scheduleDrain() {
            if (draining.compareAndSet(false, true)) {
                deliveryExecutor.execute(this::drain);
            }
        }

        private void drain() {
            try {
                while (!closed.get()) {
                    Measurement next = queue.poll();
                    if (next == null) {
                        break;
                    }
                    synchronized (observer) {
                        if (closed.get() || observer.isCancelled()) {
                            close();
                            break;
                        }
                        observer.onNext(next);
                    }
                }
            } finally {
                draining.set(false);
                if (!closed.get() && !queue.isEmpty()) {
                    scheduleDrain();
                }
            }
        }
    }
}
