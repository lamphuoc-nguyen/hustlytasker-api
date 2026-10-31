package xyz.hustlytasker.task.resource;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** A list's rows cost one item query, one file query and one lookup per library target, however many rows the page holds. */
class TaskResourceListFillTest {

    private record Stored(String id, String taskId, String slot, String kind, String url, String fileId, String assetId, String folderId, String label) {
    }

    private static ResultSet resultSet(Stored s) throws SQLException {
        ResultSet r = mock(ResultSet.class);
        when(r.getString("id")).thenReturn(s.id());
        when(r.getString("taskId")).thenReturn(s.taskId());
        when(r.getString("slot")).thenReturn(s.slot());
        when(r.getString("kind")).thenReturn(s.kind());
        when(r.getString("url")).thenReturn(s.url());
        when(r.getString("resourceFileId")).thenReturn(s.fileId());
        when(r.getString("libraryAssetId")).thenReturn(s.assetId());
        when(r.getString("libraryFolderId")).thenReturn(s.folderId());
        when(r.getString("label")).thenReturn(s.label());
        return r;
    }

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ResourceFileLookup storage = mock(ResourceFileLookup.class);
    private final TaskResourceService service = new TaskResourceService(db, null, null, storage, null, null);

    @SuppressWarnings("unchecked")
    private void stored(Stored... items) {
        when(db.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class))).thenAnswer(call -> {
            RowMapper<Object> mapper = call.getArgument(2);
            List<Object> rows = new ArrayList<>();
            for (Stored item : items) {
                rows.add(mapper.mapRow(resultSet(item), 0));
            }
            return rows;
        });
    }

    private static TaskListItemResponse row(String id) {
        return TaskListItemResponse.builder().id(id).build();
    }

    @Test
    @SuppressWarnings("unchecked")
    void fillsEveryRowFromOneQuery() {
        stored(new Stored("i1", "t1", "RAW_FOOTAGE", "URL", "https://raw.example", null, null, null, "Raw"),
                new Stored("i2", "t1", "RAW_FOOTAGE", "FILE", null, "f1", null, null, null),
                new Stored("i3", "t2", "REFERENCES", "FILE", null, "f1", null, null, "Named"),
                new Stored("i4", "t2", "BROLLS", "FILE", null, "gone", null, null, null));
        when(storage.fileInfos(eq("ws"), any())).thenAnswer(call -> {
            Collection<String> ids = call.getArgument(1);
            assertEquals(2, ids.size(), "each file once");
            return Map.of("f1", new ResourceFileLookup.FileInfo("f1", "cut.mp4", 10, "video/mp4"));
        });
        TaskListItemResponse first = row("t1");
        TaskListItemResponse second = row("t2");
        TaskListItemResponse bare = row("t3");

        service.fillAll("caller", "ws", List.of(first, second, bare));

        verify(db, times(1)).query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class));
        verify(storage, times(1)).fileInfos(eq("ws"), any());
        verify(storage, never()).fileInfo(any(), any());
        assertEquals("https://raw.example", first.getRawFootageUrl());
        assertEquals(2, first.getRawResourceCount());
        assertEquals("Raw", first.getRawResourceLabel());
        assertEquals("cut.mp4", first.getResourceItems().get(1).label(), "a file with no label shows its name");
        assertEquals("Named", second.getResourceItems().get(0).label());
        assertFalse(second.getResourceItems().get(1).available(), "a file that is gone shows as unavailable");
        assertTrue(bare.getResourceItems().isEmpty());
        assertEquals(0, bare.getRawResourceCount());
    }

    @Test
    void readsEachLibraryTargetOnce() {
        stored(new Stored("i1", "t1", "REFERENCES", "LIBRARY_ASSET", null, null, "a1", null, null),
                new Stored("i2", "t2", "REFERENCES", "LIBRARY_ASSET", null, null, "a1", null, null),
                new Stored("i3", "t2", "BROLLS", "LIBRARY_FOLDER", null, null, null, "hidden", null));
        when(storage.fileInfos(eq("ws"), any())).thenReturn(Map.of());
        when(storage.library("caller", "ws", "LIBRARY_ASSET", "a1")).thenReturn(new ResourceFileLookup.LibraryInfo("Logo", "/files/a1"));
        TaskListItemResponse first = row("t1");
        TaskListItemResponse second = row("t2");

        service.fillAll("caller", "ws", List.of(first, second));

        verify(storage, times(1)).library("caller", "ws", "LIBRARY_ASSET", "a1");
        verify(storage, times(1)).library("caller", "ws", "LIBRARY_FOLDER", "hidden");
        assertEquals("/files/a1", second.getResourceItems().get(0).url());
        assertEquals("Unavailable", second.getResourceItems().get(1).label(), "a target the caller cannot open stays unavailable");
    }

    @Test
    void anEmptyPageAsksNothing() {
        service.fillAll("caller", "ws", List.of());
        verifyNoInteractions(db, storage);
    }
}
