package com.example.floodmonitor;

import com.example.floodmonitor.grpc.error.GrpcExceptionInterceptor;
import com.example.floodmonitor.grpc.mapper.ProtoMapper;
import com.example.floodmonitor.grpc.proto.FloodMonitorServiceGrpc;
import com.example.floodmonitor.grpc.proto.GetLatestMeasurementRequest;
import com.example.floodmonitor.grpc.proto.GetStationRequest;
import com.example.floodmonitor.grpc.proto.ListAlertsRequest;
import com.example.floodmonitor.grpc.proto.ListAlertsResponse;
import com.example.floodmonitor.grpc.proto.ListMeasurementsRequest;
import com.example.floodmonitor.grpc.proto.ListMeasurementsResponse;
import com.example.floodmonitor.grpc.proto.ListStationsRequest;
import com.example.floodmonitor.grpc.proto.ListStationsResponse;
import com.example.floodmonitor.grpc.proto.Measurement;
import com.example.floodmonitor.grpc.proto.Station;
import com.example.floodmonitor.grpc.proto.StationStatus;
import com.example.floodmonitor.grpc.proto.SubscribeMeasurementsRequest;
import com.example.floodmonitor.grpc.proto.WarningLevel;
import com.example.floodmonitor.grpc.service.FloodMonitorGrpcService;
import com.example.floodmonitor.grpc.stream.MeasurementSubscriptionManager;
import com.example.floodmonitor.repository.MeasurementRepository;
import com.example.floodmonitor.repository.StationRepository;
import com.example.floodmonitor.service.MeasurementService;
import io.grpc.Context;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class FloodMonitorGrpcTest {

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Autowired FloodMonitorGrpcService grpcService;
    @Autowired StationRepository stationRepository;
    @Autowired MeasurementRepository measurementRepository;
    @Autowired MeasurementService measurementService;
    @Autowired MeasurementSubscriptionManager subscriptionManager;

    private Server server;
    private ManagedChannel channel;
    private FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub blockingStub;
    private FloodMonitorServiceGrpc.FloodMonitorServiceStub asyncStub;

    @BeforeEach
    void setUp() throws Exception {
        measurementRepository.deleteAll();
        com.example.floodmonitor.model.Station st1 = stationRepository.findById("ST-001").orElseThrow();
        add(st1, now.minus(3, ChronoUnit.HOURS), 300);
        add(st1, now.minus(2, ChronoUnit.HOURS), 450);
        add(st1, now.minus(1, ChronoUnit.HOURS), 600);
        add(st1, now, 320);

        com.example.floodmonitor.model.Station st2 = stationRepository.findById("ST-002").orElseThrow();
        add(st2, now, 520);

        String serverName = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(grpcService)
                .intercept(new GrpcExceptionInterceptor())
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(serverName)
                .directExecutor()
                .build();
        blockingStub = FloodMonitorServiceGrpc.newBlockingStub(channel);
        asyncStub = FloodMonitorServiceGrpc.newStub(channel);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (channel != null) {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
        if (server != null) {
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private void add(com.example.floodmonitor.model.Station station, Instant timestamp, double waterLevel) {
        com.example.floodmonitor.model.Measurement previous =
                measurementRepository.findLatest(station.getId()).orElse(null);
        measurementService.addMeasurement(station,
                new com.example.floodmonitor.model.Measurement(
                        station.getId(), timestamp, waterLevel, 1000, 0, 12, 80,
                        com.example.floodmonitor.model.StationStatus.ONLINE),
                previous);
    }

    @Test
    void retrieveAllStations() {
        ListStationsResponse response = blockingStub.listStations(ListStationsRequest.getDefaultInstance());
        assertEquals(5, response.getStationsCount());
    }

    @Test
    void retrieveExistingStation() {
        Station station = blockingStub.getStation(GetStationRequest.newBuilder().setStationId("ST-001").build());
        assertEquals("ST-001", station.getId());
        assertEquals("Donau", station.getRiver());
        assertTrue(station.getIsActive());
    }

    @Test
    void unknownStationReturnsNotFound() {
        StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                blockingStub.getStation(GetStationRequest.newBuilder().setStationId("ST-999").build()));
        assertEquals(Status.Code.NOT_FOUND, ex.getStatus().getCode());
    }

    @Test
    void retrieveLatestMeasurement() {
        Measurement latest = blockingStub.getLatestMeasurement(
                GetLatestMeasurementRequest.newBuilder().setStationId("ST-001").build());
        assertEquals("ST-001", latest.getStationId());
        assertEquals(320.0, latest.getWaterLevel());
        assertEquals(WarningLevel.WARNING_LEVEL_NORMAL, latest.getWarningLevel());
    }

    @Test
    void filterMeasurementsByPeriod() {
        Instant from = now.minus(2, ChronoUnit.HOURS);
        Instant to = now.minus(1, ChronoUnit.HOURS);
        ListMeasurementsResponse response = blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setFrom(ProtoMapper.toTimestamp(from))
                        .setTo(ProtoMapper.toTimestamp(to))
                        .build());
        assertEquals(2, response.getMeasurementsCount());
        assertEquals(600.0, response.getMeasurements(0).getWaterLevel());
        assertEquals(450.0, response.getMeasurements(1).getWaterLevel());
    }

    @Test
    void rejectFromAfterTo() {
        StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setFrom(ProtoMapper.toTimestamp(now))
                        .setTo(ProtoMapper.toTimestamp(now.minus(1, ChronoUnit.HOURS)))
                        .build()));
        assertEquals(Status.Code.INVALID_ARGUMENT, ex.getStatus().getCode());
    }

    @Test
    void distinguishOmittedIsActiveFromFalse() {
        ListStationsResponse all = blockingStub.listStations(ListStationsRequest.getDefaultInstance());
        ListStationsResponse inactive = blockingStub.listStations(
                ListStationsRequest.newBuilder().setIsActive(false).build());
        ListStationsResponse active = blockingStub.listStations(
                ListStationsRequest.newBuilder().setIsActive(true).build());

        assertEquals(5, all.getStationsCount());
        assertEquals(1, inactive.getStationsCount());
        assertEquals("ST-005", inactive.getStations(0).getId());
        assertFalse(inactive.getStations(0).getIsActive());
        assertEquals(4, active.getStationsCount());
    }

    @Test
    void calculateWarningLevelsIncludingThresholds() {
        com.example.floodmonitor.model.Station st1 = stationRepository.findById("ST-001").orElseThrow();
        measurementRepository.deleteAll();
        add(st1, now.minus(2, ChronoUnit.MINUTES), 449.9);
        add(st1, now.minus(1, ChronoUnit.MINUTES), 450.0);
        add(st1, now, 600.0);

        ListMeasurementsResponse response = blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder().setStationId("ST-001").build());

        assertEquals(WarningLevel.WARNING_LEVEL_CRITICAL, response.getMeasurements(0).getWarningLevel());
        assertEquals(WarningLevel.WARNING_LEVEL_WARNING, response.getMeasurements(1).getWarningLevel());
        assertEquals(WarningLevel.WARNING_LEVEL_NORMAL, response.getMeasurements(2).getWarningLevel());
    }

    @Test
    void applyDefaultLimitAndRejectInvalidLimits() {
        com.example.floodmonitor.model.Station st1 = stationRepository.findById("ST-001").orElseThrow();
        measurementRepository.deleteAll();
        for (int i = 0; i < 105; i++) {
            add(st1, now.minus(105 - i, ChronoUnit.SECONDS), 300);
        }

        ListMeasurementsResponse defaultLimited = blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder().setStationId("ST-001").build());
        assertEquals(100, defaultLimited.getMeasurementsCount());

        for (int invalid : List.of(0, -1, 1001)) {
            StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                    blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                            .setStationId("ST-001")
                            .setLimit(invalid)
                            .build()));
            assertEquals(Status.Code.INVALID_ARGUMENT, ex.getStatus().getCode());
        }
    }

    @Test
    void returnEmptyListWhenNoMeasurementsMatch() {
        ListMeasurementsResponse response = blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setWarningLevel(WarningLevel.WARNING_LEVEL_UNKNOWN)
                        .build());
        assertEquals(0, response.getMeasurementsCount());

        ListAlertsResponse alerts = blockingStub.listAlerts(
                ListAlertsRequest.newBuilder().setRiver("Unbekannt").build());
        assertEquals(0, alerts.getAlertsCount());
    }

    @Test
    void deliverMultipleNewMeasurementsThroughSubscription() throws Exception {
        List<Measurement> received = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(2);

        Context.CancellableContext ctx = Context.current().withCancellation();
        ctx.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(Measurement value) {
                        received.add(value);
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable t) {}

                    @Override
                    public void onCompleted() {}
                }));

        com.example.floodmonitor.model.Station st1 = stationRepository.findById("ST-001").orElseThrow();
        add(st1, now.plusSeconds(10), 330);
        add(st1, now.plusSeconds(20), 470);

        assertTrue(latch.await(3, TimeUnit.SECONDS));
        assertEquals(2, received.size());
        assertEquals(330.0, received.get(0).getWaterLevel());
        assertEquals(470.0, received.get(1).getWaterLevel());
        ctx.cancel(null);
    }

    @Test
    void excludeMeasurementsFromOtherStationsOrWarningLevels() throws Exception {
        List<Measurement> received = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);

        Context.CancellableContext ctx = Context.current().withCancellation();
        ctx.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setWarningLevel(WarningLevel.WARNING_LEVEL_CRITICAL)
                        .build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(Measurement value) {
                        received.add(value);
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable t) {}

                    @Override
                    public void onCompleted() {}
                }));

        com.example.floodmonitor.model.Station st1 = stationRepository.findById("ST-001").orElseThrow();
        com.example.floodmonitor.model.Station st2 = stationRepository.findById("ST-002").orElseThrow();
        add(st2, now.plusSeconds(10), 700);
        add(st1, now.plusSeconds(10), 310);
        add(st1, now.plusSeconds(20), 610);

        assertTrue(latch.await(3, TimeUnit.SECONDS));
        assertEquals(1, received.size());
        assertEquals("ST-001", received.get(0).getStationId());
        assertEquals(WarningLevel.WARNING_LEVEL_CRITICAL, received.get(0).getWarningLevel());
        ctx.cancel(null);
    }

    @Test
    void removeSubscriptionAfterClientCancellation() throws Exception {
        Context.CancellableContext ctx = Context.current().withCancellation();
        ctx.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(Measurement value) {}

                    @Override
                    public void onError(Throwable t) {}

                    @Override
                    public void onCompleted() {}
                }));

        assertEquals(1, subscriptionManager.activeCount());
        ctx.cancel(null);
        Thread.sleep(50);
        assertEquals(0, subscriptionManager.activeCount());
    }

    @Test
    void observeDeadlineExceededForDelayedRequest() throws Exception {
        String slowServerName = InProcessServerBuilder.generateName();
        Server slowServer = InProcessServerBuilder.forName(slowServerName)
                .addService(grpcService)
                .intercept(new ServerInterceptor() {
                    @Override
                    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                        try {
                            Thread.sleep(150);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return next.startCall(call, headers);
                    }
                })
                .build()
                .start();
        ManagedChannel slowChannel = InProcessChannelBuilder.forName(slowServerName).build();
        try {
            FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub slowStub =
                    FloodMonitorServiceGrpc.newBlockingStub(slowChannel)
                            .withDeadlineAfter(30, TimeUnit.MILLISECONDS);
            StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                    slowStub.getStation(GetStationRequest.newBuilder().setStationId("ST-001").build()));
            assertEquals(Status.Code.DEADLINE_EXCEEDED, ex.getStatus().getCode());
        } finally {
            slowChannel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            slowServer.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void preserveTimestampsAndEnumsDuringObjectMapping() {
        Instant ts = Instant.parse("2026-05-01T10:15:30.123Z");
        com.example.floodmonitor.model.Measurement domain =
                new com.example.floodmonitor.model.Measurement(
                        "ST-001", ts, 460.0, 900.0, 12.5, 14.0, 75,
                        com.example.floodmonitor.model.StationStatus.MAINTENANCE);
        domain.setWarningLevel(com.example.floodmonitor.model.WarningLevel.WARNING);

        Measurement proto = ProtoMapper.toProtoMeasurement(domain);
        assertEquals(ts, ProtoMapper.toInstant(proto.getTimestamp()));
        assertEquals(StationStatus.STATION_STATUS_MAINTENANCE, proto.getStatus());
        assertEquals(WarningLevel.WARNING_LEVEL_WARNING, proto.getWarningLevel());
        assertEquals(com.example.floodmonitor.model.WarningLevel.WARNING,
                ProtoMapper.toDomainWarningLevel(proto.getWarningLevel()));
    }
}
