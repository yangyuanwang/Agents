package com.example.rag.service;

import com.example.rag.persistence.entity.FileObjectEntity;
import com.example.rag.persistence.mapper.FileObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/** Repairs the materialized reference projection from retained DocumentVersion facts. */
@Service
public class FileObjectReferenceReconciliationService {
    private static final Logger log = LoggerFactory.getLogger(FileObjectReferenceReconciliationService.class);
    private final FileObjectMapper files;
    private final AuditLogService audit;

    public FileObjectReferenceReconciliationService(FileObjectMapper files, AuditLogService audit) {
        this.files = files;
        this.audit = audit;
    }

    @Scheduled(fixedDelayString = "${app.file.ref-count-reconcile-interval-ms:300000}")
    @Transactional
    public void reconcile() {
        for (FileObjectEntity file : files.findReferenceCountMismatches(100)) {
            FileObjectEntity locked = files.selectByIdForUpdate(file.getId());
            if (locked == null) continue;
            Integer stored = locked.getRefCount();
            int expected = files.countVersionReferences(locked.getTenantId(), locked.getId());
            if (stored != null && stored == expected) continue;
            int updated = files.reconcileReferenceCount(file.getId());
            if (updated == 1) {
                audit.record(null, file.getTenantId(), "FILE_OBJECT_REF_COUNT_RECONCILED", "FILE_OBJECT", file.getId(),
                        Map.of("storedRefCount", stored == null ? -1 : stored, "expectedRefCount", expected));
                log.error("Reconciled FileObject reference count for {} (stored={}, expected={})", file.getId(), stored, expected);
            }
        }
    }
}

