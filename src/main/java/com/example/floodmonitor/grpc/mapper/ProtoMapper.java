package com.example.floodmonitor.grpc.mapper;

import com.example.floodmonitor.exception.InvalidRequestException;
import com.example.floodmonitor.grpc.proto.Alert;
import com.example.floodmonitor.grpc.proto.Location;
import com.example.floodmonitor.grpc.proto.Measurement;
import com.example.floodmonitor.grpc.proto.Station;
import com.example.floodmonitor.grpc.proto.StationStatus;
import com.example.floodmonitor.grpc.proto.WarningLevel;
import com.google.protobuf.Timestamp;

import java.time.Instant;

public final class ProtoMapper {

    private ProtoMapper() {}

    public static Timestamp toTimestamp(Instant instant) {
        if (instant == null) {
            return Timestamp.getDefaultInstance();
        }
        return Timestamp.newBuilder()
                .setSeconds(instant.getEpochSecond())
                .setNanos(instant.getNano())
                .build();
    }

    public static Instant toInstant(Timestamp timestamp) {
        return Instant.ofEpochSecond(timestamp.getSeconds(), timestamp.getNanos());
    }

    public static WarningLevel toProtoWarningLevel(com.example.floodmonitor.model.WarningLevel level) {
        if (level == null) {
            return WarningLevel.WARNING_LEVEL_UNSPECIFIED;
        }
        return switch (level) {
            case NORMAL -> WarningLevel.WARNING_LEVEL_NORMAL;
            case WARNING -> WarningLevel.WARNING_LEVEL_WARNING;
            case CRITICAL -> WarningLevel.WARNING_LEVEL_CRITICAL;
            case UNKNOWN -> WarningLevel.WARNING_LEVEL_UNKNOWN;
        };
    }

    public static com.example.floodmonitor.model.WarningLevel toDomainWarningLevel(WarningLevel level) {
        return switch (level) {
            case WARNING_LEVEL_NORMAL -> com.example.floodmonitor.model.WarningLevel.NORMAL;
            case WARNING_LEVEL_WARNING -> com.example.floodmonitor.model.WarningLevel.WARNING;
            case WARNING_LEVEL_CRITICAL -> com.example.floodmonitor.model.WarningLevel.CRITICAL;
            case WARNING_LEVEL_UNKNOWN -> com.example.floodmonitor.model.WarningLevel.UNKNOWN;
            case WARNING_LEVEL_UNSPECIFIED, UNRECOGNIZED ->
                    throw new InvalidRequestException("Ungültige Warnstufe: " + level);
        };
    }

    public static StationStatus toProtoStationStatus(com.example.floodmonitor.model.StationStatus status) {
        if (status == null) {
            return StationStatus.STATION_STATUS_UNSPECIFIED;
        }
        return switch (status) {
            case ONLINE -> StationStatus.STATION_STATUS_ONLINE;
            case MAINTENANCE -> StationStatus.STATION_STATUS_MAINTENANCE;
            case OFFLINE -> StationStatus.STATION_STATUS_OFFLINE;
        };
    }

    public static Station toProtoStation(com.example.floodmonitor.model.Station station) {
        Station.Builder builder = Station.newBuilder()
                .setId(station.getId())
                .setName(station.getName())
                .setRiver(station.getRiver())
                .setNormalWaterLevel(station.getNormalWaterLevel())
                .setWarningWaterLevel(station.getWarningWaterLevel())
                .setCriticalWaterLevel(station.getCriticalWaterLevel())
                .setIsActive(station.isActive())
                .setStatus(toProtoStationStatus(station.getStatus()))
                .setCurrentWarningLevel(toProtoWarningLevel(station.getCurrentWarningLevel()));

        if (station.getLocation() != null) {
            builder.setLocation(Location.newBuilder()
                    .setLatitude(station.getLocation().getLatitude())
                    .setLongitude(station.getLocation().getLongitude())
                    .build());
        }
        return builder.build();
    }

    public static Measurement toProtoMeasurement(com.example.floodmonitor.model.Measurement measurement) {
        return Measurement.newBuilder()
                .setStationId(measurement.getStationId())
                .setTimestamp(toTimestamp(measurement.getTimestamp()))
                .setWaterLevel(measurement.getWaterLevel())
                .setFlowRate(measurement.getFlowRate())
                .setRainfall(measurement.getRainfall())
                .setTemperature(measurement.getTemperature())
                .setBatteryLevel(measurement.getBatteryLevel())
                .setStatus(toProtoStationStatus(measurement.getStatus()))
                .setWarningLevel(toProtoWarningLevel(measurement.getWarningLevel()))
                .build();
    }

    public static Alert toProtoAlert(com.example.floodmonitor.model.Alert alert) {
        return Alert.newBuilder()
                .setStationId(alert.getStationId())
                .setStationName(alert.getStationName())
                .setRiver(alert.getRiver())
                .setWarningLevel(toProtoWarningLevel(alert.getWarningLevel()))
                .setWaterLevel(alert.getWaterLevel())
                .setWarningWaterLevel(alert.getWarningWaterLevel())
                .setCriticalWaterLevel(alert.getCriticalWaterLevel())
                .setTimestamp(toTimestamp(alert.getTimestamp()))
                .setMessage(alert.getMessage())
                .build();
    }
}
