package org.contractcompare.job;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.*;
import org.contractcompare.storage.ObjectStore;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

class OrphanReconcilerTest {
    @Test
    void reclaimsOnlyOldUnreferencedManagedKeysAfterObtainingLease() {
        var db = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        var store = mock(ObjectStore.class);
        when(db.sql(startsWith("UPDATE maintenance_lease SET claim_token="))
                        .param(anyString())
                        .update())
                .thenReturn(1);
        when(db.sql(startsWith("SELECT cursor_value"))
                        .query(any(ColumnMapRowMapper.class))
                        .single())
                .thenReturn(Collections.singletonMap("cursor_value", null));
        String prefix = "subjects/" + UUID.randomUUID() + "/files/";
        String orphan = prefix + UUID.randomUUID(),
                referenced = prefix + UUID.randomUUID(),
                recent = prefix + UUID.randomUUID();
        when(db.sql(startsWith("SELECT (SELECT COUNT(*)"))
                        .params(any(Object[].class))
                        .query(Long.class)
                        .single())
                .thenReturn(0L, 1L);
        Instant old = Instant.now().minusSeconds(90000);
        when(store.scanManaged(null))
                .thenReturn(
                        new ObjectStore.ScanPage(
                                List.of(
                                        new ObjectStore.StoredObject(orphan, old),
                                        new ObjectStore.StoredObject(orphan, old),
                                        new ObjectStore.StoredObject(referenced, old),
                                        new ObjectStore.StoredObject(recent, Instant.now()),
                                        new ObjectStore.StoredObject("unmanaged/keep", old)),
                                "next-cursor"));
        new OrphanReconciler(db, store).reconcile();
        verify(store).purgeExact(orphan);
        verify(store, never()).purgeExact(referenced);
        verify(store, never()).purgeExact(recent);
        verify(store, never()).purgeExact("unmanaged/keep");
        verify(store, times(1)).purgeExact(anyString());
    }

    @Test
    void anotherWorkersLeasePreventsAnyStorageScan() {
        var db = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        var store = mock(ObjectStore.class);
        when(db.sql(startsWith("UPDATE maintenance_lease SET claim_token="))
                        .param(anyString())
                        .update())
                .thenReturn(0);
        new OrphanReconciler(db, store).reconcile();
        verifyNoInteractions(store);
    }
}
