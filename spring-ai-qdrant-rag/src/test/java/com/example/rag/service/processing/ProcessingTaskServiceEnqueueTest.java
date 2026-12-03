package com.example.rag.service.processing;

import com.example.rag.config.ProcessingProperties;
import com.example.rag.persistence.entity.ProcessingTaskEntity;
import com.example.rag.persistence.mapper.ProcessingTaskMapper;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProcessingTaskServiceEnqueueTest {

    @Test
    void concurrentEnqueueReturnsDatabaseWinner() {
        ProcessingTaskMapper mapper = mock(ProcessingTaskMapper.class);
        ProcessingProperties properties = new ProcessingProperties();
        ProcessingTaskService service = new ProcessingTaskService(mapper, properties);
        ProcessingTaskEntity winner = new ProcessingTaskEntity();
        when(mapper.selectOpenForResource("DOCUMENT_VERSION", UUID.fromString("00000000-0000-0000-0000-000000000001")))
                .thenReturn(winner);

        ProcessingTaskEntity result = service.enqueue("DOCUMENT_VERSION",
                UUID.fromString("00000000-0000-0000-0000-000000000001"), "PROCESS_DOCUMENT_VERSION",
                UUID.randomUUID(), null, 0);

        assertSame(winner, result);
        verify(mapper).insertIfNoOpenTask(any(ProcessingTaskEntity.class));
    }

    @Test
    void newEnqueueReturnsInsertedTaskWhenNoConcurrentWinnerExists() {
        ProcessingTaskMapper mapper = mock(ProcessingTaskMapper.class);
        ProcessingProperties properties = new ProcessingProperties();
        ProcessingTaskService service = new ProcessingTaskService(mapper, properties);
        AtomicReference<ProcessingTaskEntity> inserted = new AtomicReference<>();
        when(mapper.insertIfNoOpenTask(any(ProcessingTaskEntity.class))).thenAnswer(invocation -> {
            inserted.set(invocation.getArgument(0));
            return 1;
        });
        when(mapper.selectOpenForResource("DOCUMENT_VERSION", UUID.fromString("00000000-0000-0000-0000-000000000002")))
                .thenReturn(null);
        when(mapper.selectById(any(UUID.class))).thenAnswer(invocation -> {
            ProcessingTaskEntity task = inserted.get();
            return task != null && task.getId().equals(invocation.getArgument(0)) ? task : null;
        });

        ProcessingTaskEntity result = service.enqueue("DOCUMENT_VERSION",
                UUID.fromString("00000000-0000-0000-0000-000000000002"), "PROCESS_DOCUMENT_VERSION",
                UUID.randomUUID(), null, 0);

        org.junit.jupiter.api.Assertions.assertEquals("QUEUED", result.getStatus());
        verify(mapper).insertIfNoOpenTask(any(ProcessingTaskEntity.class));
    }
}
