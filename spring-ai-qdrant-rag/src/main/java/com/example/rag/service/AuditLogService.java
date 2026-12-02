package com.example.rag.service;

import com.example.rag.common.TraceIdFilter;
import com.example.rag.persistence.entity.AuditLogEntity;
import com.example.rag.persistence.mapper.AuditLogMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * Append-only audit writer for security-sensitive management and authorization changes.
 * Details are restricted to caller-supplied identifiers/roles; credentials, invitation tokens,
 * document contents, and request bodies must never be passed here.
 */
@Service
public class AuditLogService {
    private final AuditLogMapper mapper;
    private final ObjectMapper objectMapper;

    public AuditLogService(AuditLogMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    /** Joins the business transaction so a successful change and its audit row commit together. */
    @Transactional
    public void record(UUID actorUserId, UUID tenantId, String action, String resourceType,
                       UUID resourceId, Map<String, ?> details) {
        write(actorUserId, tenantId, action, resourceType, resourceId, "SUCCESS", details);
    }

    /** Denials survive the enclosing read-only/rollback transaction. Never include request payloads. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordDenied(UUID actorUserId, UUID tenantId, String action, String resourceType,
                             UUID resourceId) {
        write(actorUserId, tenantId, action, resourceType, resourceId, "DENIED", Map.of());
    }

    private void write(UUID actorUserId, UUID tenantId, String action, String resourceType,
                       UUID resourceId, String outcome, Map<String, ?> details) {
        AuditLogEntity row = new AuditLogEntity();
        row.setId(UUID.randomUUID());
        row.setTenantId(tenantId);
        row.setActorUserId(actorUserId);
        row.setAction(action);
        row.setResourceType(resourceType);
        row.setResourceId(resourceId);
        row.setTraceId(TraceIdFilter.currentTraceId());
        row.setOutcome(outcome);
        row.setDetails(toJson(details));
        row.setCreatedAt(LocalDateTime.now());
        mapper.insert(row);
    }

    private String toJson(Map<String, ?> details) {
        if (details == null || details.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(details);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize audit details", e);
        }
    }
}
