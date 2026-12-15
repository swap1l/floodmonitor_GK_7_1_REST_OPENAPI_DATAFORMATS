package com.example.floodmonitor.grpc.error;

import com.example.floodmonitor.exception.ForbiddenException;
import com.example.floodmonitor.exception.InvalidRequestException;
import com.example.floodmonitor.exception.NoMeasurementException;
import com.example.floodmonitor.exception.StationConflictException;
import com.example.floodmonitor.exception.StationNotFoundException;
import com.example.floodmonitor.exception.UnauthorizedException;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GrpcExceptionMapper {

    private static final Logger log = LoggerFactory.getLogger(GrpcExceptionMapper.class);

    private GrpcExceptionMapper() {}

    public static Status toStatus(Throwable ex) {
        if (ex instanceof StatusRuntimeException sre) {
            return sre.getStatus();
        }
        if (ex instanceof StatusException se) {
            return se.getStatus();
        }
        if (ex instanceof StationNotFoundException || ex instanceof NoMeasurementException) {
            return Status.NOT_FOUND.withDescription(ex.getMessage());
        }
        if (ex instanceof InvalidRequestException || ex instanceof IllegalArgumentException) {
            return Status.INVALID_ARGUMENT.withDescription(ex.getMessage());
        }
        if (ex instanceof StationConflictException) {
            return Status.ALREADY_EXISTS.withDescription(ex.getMessage());
        }
        if (ex instanceof UnauthorizedException) {
            return Status.UNAUTHENTICATED.withDescription(ex.getMessage());
        }
        if (ex instanceof ForbiddenException) {
            return Status.PERMISSION_DENIED.withDescription(ex.getMessage());
        }
        log.error("Unerwarteter gRPC-Fehler", ex);
        return Status.INTERNAL.withDescription("Interner Serverfehler");
    }
}
