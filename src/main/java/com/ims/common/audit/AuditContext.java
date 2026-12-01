package com.ims.common.audit;

import org.slf4j.MDC;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Holds request/job actor metadata for AuditRecorder and PlatformAuditRecorder.
 */
public final class AuditContext {

    public record Snapshot(
            ActorType actorType,
            UUID actorId,
            String actorName,
            UUID supportSessionId,
            String requestId,
            String ip,
            String userAgent,
            AuditSource source,
            String correlationId
    ) {
        public static Snapshot systemJob(String jobName) {
            return new Snapshot(
                    ActorType.SYSTEM_JOB,
                    null,
                    jobName,
                    null,
                    UUID.randomUUID().toString(),
                    null,
                    null,
                    AuditSource.SYSTEM_JOB,
                    null
            );
        }

        public static Snapshot systemJob(String jobName, String correlationId) {
            return new Snapshot(
                    ActorType.SYSTEM_JOB,
                    null,
                    jobName,
                    null,
                    UUID.randomUUID().toString(),
                    null,
                    null,
                    AuditSource.SYSTEM_JOB,
                    correlationId
            );
        }

        public Snapshot withSource(AuditSource nextSource, String nextCorrelationId) {
            return new Snapshot(
                    this.actorType,
                    this.actorId,
                    this.actorName,
                    this.supportSessionId,
                    this.requestId,
                    this.ip,
                    this.userAgent,
                    nextSource != null ? nextSource : this.source,
                    nextCorrelationId != null ? nextCorrelationId : this.correlationId
            );
        }
    }

    private static final ThreadLocal<Snapshot> CURRENT = new ThreadLocal<>();

    private AuditContext() {
    }

    public static boolean isBound() {
        return CURRENT.get() != null;
    }

    public static Snapshot capture() {
        Snapshot s = CURRENT.get();
        if (s != null) {
            return s;
        }
        return new Snapshot(
                ActorType.DEFAULT,
                null,
                "Unknown",
                null,
                MDC.get("requestId"),
                null,
                null,
                AuditSource.SYSTEM_JOB,
                null
        );
    }

    public static UUID currentActorId() {
        Snapshot s = CURRENT.get();
        return s != null ? s.actorId() : null;
    }

    public static void runWith(Snapshot snapshot, Runnable action) {
        callWith(snapshot, () -> {
            action.run();
            return null;
        });
    }

    public static <T> T callWith(Snapshot snapshot, Supplier<T> action) {
        Snapshot prev = CURRENT.get();
        String prevReqId = MDC.get("requestId");
        try {
            if (snapshot != null) {
                CURRENT.set(snapshot);
                if (snapshot.requestId() != null) {
                    MDC.put("requestId", snapshot.requestId());
                }
            } else {
                CURRENT.remove();
            }
            return action.get();
        } finally {
            if (prev != null) {
                CURRENT.set(prev);
            } else {
                CURRENT.remove();
            }
            if (prevReqId != null) {
                MDC.put("requestId", prevReqId);
            } else {
                MDC.remove("requestId");
            }
        }
    }

    public static void withSource(AuditSource source, String correlationId, Runnable action) {
        callWith(capture().withSource(source, correlationId), () -> {
            action.run();
            return null;
        });
    }

    public static <T> T withSource(AuditSource source, String correlationId, Supplier<T> action) {
        return callWith(capture().withSource(source, correlationId), action);
    }
}
