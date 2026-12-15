package com.example.floodmonitor.grpc.service;

import com.example.floodmonitor.exception.InvalidRequestException;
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
import com.example.floodmonitor.grpc.proto.SubscribeMeasurementsRequest;
import com.example.floodmonitor.grpc.stream.MeasurementSubscriptionManager;
import com.example.floodmonitor.model.WarningLevel;
import com.example.floodmonitor.service.AlertService;
import com.example.floodmonitor.service.MeasurementService;
import com.example.floodmonitor.service.StationService;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
public class FloodMonitorGrpcService extends FloodMonitorServiceGrpc.FloodMonitorServiceImplBase {

    private final StationService stationService;
    private final MeasurementService measurementService;
    private final AlertService alertService;
    private final MeasurementSubscriptionManager subscriptionManager;

    public FloodMonitorGrpcService(StationService stationService,
                                   MeasurementService measurementService,
                                   AlertService alertService,
                                   MeasurementSubscriptionManager subscriptionManager) {
        this.stationService = stationService;
        this.measurementService = measurementService;
        this.alertService = alertService;
        this.subscriptionManager = subscriptionManager;
    }

    @Override
    public void listStations(ListStationsRequest request, StreamObserver<ListStationsResponse> responseObserver) {
        String river = request.hasRiver() ? request.getRiver() : null;
        Boolean isActive = request.hasIsActive() ? request.getIsActive() : null;
        WarningLevel warningLevel = request.hasWarningLevel()
                ? ProtoMapper.toDomainWarningLevel(request.getWarningLevel())
                : null;

        ListStationsResponse.Builder response = ListStationsResponse.newBuilder();
        stationService.findAll(river, isActive, warningLevel).stream()
                .map(ProtoMapper::toProtoStation)
                .forEach(response::addStations);

        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getStation(GetStationRequest request, StreamObserver<Station> responseObserver) {
        String stationId = requireStationId(request.getStationId());
        Station station = ProtoMapper.toProtoStation(stationService.findById(stationId));
        responseObserver.onNext(station);
        responseObserver.onCompleted();
    }

    @Override
    public void getLatestMeasurement(GetLatestMeasurementRequest request, StreamObserver<Measurement> responseObserver) {
        String stationId = requireStationId(request.getStationId());
        Measurement latest = ProtoMapper.toProtoMeasurement(measurementService.getLatest(stationId));
        responseObserver.onNext(latest);
        responseObserver.onCompleted();
    }

    @Override
    public void listMeasurements(ListMeasurementsRequest request,
                                 StreamObserver<ListMeasurementsResponse> responseObserver) {
        String stationId = requireStationId(request.getStationId());
        Instant from = request.hasFrom() ? ProtoMapper.toInstant(request.getFrom()) : null;
        Instant to = request.hasTo() ? ProtoMapper.toInstant(request.getTo()) : null;
        Integer limit = request.hasLimit() ? request.getLimit() : null;
        WarningLevel warningLevel = request.hasWarningLevel()
                ? ProtoMapper.toDomainWarningLevel(request.getWarningLevel())
                : null;

        ListMeasurementsResponse.Builder response = ListMeasurementsResponse.newBuilder();
        measurementService.getHistory(stationId, from, to, limit, warningLevel).stream()
                .map(ProtoMapper::toProtoMeasurement)
                .forEach(response::addMeasurements);

        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    @Override
    public void listAlerts(ListAlertsRequest request, StreamObserver<ListAlertsResponse> responseObserver) {
        String river = request.hasRiver() ? request.getRiver() : null;
        WarningLevel warningLevel = request.hasWarningLevel()
                ? ProtoMapper.toDomainWarningLevel(request.getWarningLevel())
                : null;

        ListAlertsResponse.Builder response = ListAlertsResponse.newBuilder();
        alertService.findCurrentAlerts(warningLevel, river).stream()
                .map(ProtoMapper::toProtoAlert)
                .forEach(response::addAlerts);

        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    @Override
    public void subscribeMeasurements(SubscribeMeasurementsRequest request,
                                      StreamObserver<Measurement> responseObserver) {
        String stationId = requireStationId(request.getStationId());
        stationService.findById(stationId);
        WarningLevel warningLevel = request.hasWarningLevel()
                ? ProtoMapper.toDomainWarningLevel(request.getWarningLevel())
                : null;

        subscriptionManager.register(stationId, warningLevel,
                (ServerCallStreamObserver<Measurement>) responseObserver);
    }

    private static String requireStationId(String stationId) {
        if (stationId == null || stationId.isBlank()) {
            throw new InvalidRequestException("station_id ist erforderlich");
        }
        return stationId;
    }
}
