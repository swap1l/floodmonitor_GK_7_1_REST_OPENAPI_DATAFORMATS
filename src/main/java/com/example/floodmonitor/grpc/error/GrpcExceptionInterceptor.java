package com.example.floodmonitor.grpc.error;

import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;

/**
 * Fängt unbehandelte Exceptions in gRPC-Aufrufen zentral ab und bildet sie auf gRPC-Statuscodes ab.
 */
public class GrpcExceptionInterceptor implements ServerInterceptor {

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call,
            Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {
        ServerCall.Listener<ReqT> delegate = next.startCall(call, headers);
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(delegate) {
            @Override
            public void onHalfClose() {
                try {
                    super.onHalfClose();
                } catch (RuntimeException ex) {
                    closeWithError(call, ex);
                }
            }

            @Override
            public void onMessage(ReqT message) {
                try {
                    super.onMessage(message);
                } catch (RuntimeException ex) {
                    closeWithError(call, ex);
                }
            }
        };
    }

    private <ReqT, RespT> void closeWithError(ServerCall<ReqT, RespT> call, RuntimeException ex) {
        Status status = GrpcExceptionMapper.toStatus(ex);
        call.close(status, new Metadata());
    }
}
