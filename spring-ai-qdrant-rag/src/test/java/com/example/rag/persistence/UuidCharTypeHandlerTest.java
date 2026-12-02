package com.example.rag.persistence;

import com.example.rag.persistence.typehandler.UuidCharTypeHandler;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class UuidCharTypeHandlerTest {
    @Test
    void bindsCanonicalUuidTextAndReadsItBack() throws Exception {
        UUID value = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        PreparedStatement ps = mock(PreparedStatement.class);
        new UuidCharTypeHandler().setNonNullParameter(ps, 1, value, null);
        verify(ps).setString(1, value.toString());

        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("id")).thenReturn(value.toString());
        assertEquals(value, new UuidCharTypeHandler().getNullableResult(rs, "id"));
    }
}
