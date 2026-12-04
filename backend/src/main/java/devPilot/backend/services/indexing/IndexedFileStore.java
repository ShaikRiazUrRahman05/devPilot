package devPilot.backend.services.indexing;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import devPilot.backend.services.ai.RagSettings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Direct SQL access to the pgvector table ({@code vector_store}) for what the VectorStore API
 * does not offer: which file versions are already indexed, per-file deletes, chunk counts and
 * Postgres full-text (keyword) search.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IndexedFileStore {

    static final String TABLE = "vector_store";
    private static final String REPO = "metadata->>'" + RagSettings.METADATA_REPO_ID + "'";
    private static final String PATH = "metadata->>'" + CodeChunker.META_FILE_PATH + "'";

    private final JdbcTemplate jdbc;

    /** Full-text index so keyword search stays fast as the table grows. */
    @EventListener(ApplicationReadyEvent.class)
    public void ensureKeywordIndex() {
        try {
            jdbc.execute("CREATE INDEX IF NOT EXISTS vector_store_content_fts ON " + TABLE
                    + " USING GIN (to_tsvector('simple', content))");
        } catch (Exception ex) {
            log.warn("Could not create full-text index: {}", ex.getMessage());
        }
    }

    /** filePath -> Git blob SHA of the version currently indexed for this repository. */
    public Map<String, String> indexedFileShas(String repoId) {
        Map<String, String> result = new HashMap<>();
        jdbc.query("SELECT " + PATH + " AS path, MAX(metadata->>'" + CodeChunker.META_FILE_SHA + "') AS sha"
                + " FROM " + TABLE + " WHERE " + REPO + " = ? GROUP BY 1",
                rs -> {
                    result.put(rs.getString("path"), rs.getString("sha"));
                }, repoId);
        return result;
    }

    public int countChunks(String repoId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + TABLE + " WHERE " + REPO + " = ?",
                Integer.class, repoId);
        return n == null ? 0 : n;
    }

    public int deleteFile(String repoId, String filePath) {
        return jdbc.update("DELETE FROM " + TABLE + " WHERE " + REPO + " = ? AND " + PATH + " = ?", repoId, filePath);
    }

    public int deleteRepository(String repoId) {
        return jdbc.update("DELETE FROM " + TABLE + " WHERE " + REPO + " = ?", repoId);
    }

    /**
     * Keyword search with Postgres full-text ranking. {@code tsQuery} must come from
     * {@link KeywordQueryBuilder}, and is passed as a bind parameter (never concatenated).
     */
    public List<Document> keywordSearch(String repoId, String tsQuery, int limit) {
        if (tsQuery == null || tsQuery.isBlank()) {
            return List.of();
        }
        String sql = "SELECT id::text AS id, content, " + PATH + " AS file_path,"
                + " metadata->>'" + CodeChunker.META_LANGUAGE + "' AS language,"
                + " metadata->>'" + CodeChunker.META_START_LINE + "' AS start_line,"
                + " metadata->>'" + CodeChunker.META_END_LINE + "' AS end_line,"
                + " ts_rank_cd(to_tsvector('simple', content), q) AS rank"
                + " FROM " + TABLE + ", to_tsquery('simple', ?) q"
                + " WHERE " + REPO + " = ? AND to_tsvector('simple', content) @@ q"
                + " ORDER BY rank DESC LIMIT ?";
        return jdbc.query(sql, (rs, i) -> {
            Map<String, Object> meta = new HashMap<>();
            meta.put(RagSettings.METADATA_REPO_ID, repoId);
            meta.put(CodeChunker.META_FILE_PATH, rs.getString("file_path"));
            meta.put(CodeChunker.META_LANGUAGE, rs.getString("language"));
            putInt(meta, CodeChunker.META_START_LINE, rs.getString("start_line"));
            putInt(meta, CodeChunker.META_END_LINE, rs.getString("end_line"));
            return Document.builder().id(rs.getString("id")).text(rs.getString("content")).metadata(meta).build();
        }, tsQuery, repoId, limit);
    }

    private static void putInt(Map<String, Object> meta, String key, String value) {
        if (value == null) {
            return;
        }
        try {
            meta.put(key, Integer.parseInt(value));
        } catch (NumberFormatException ignored) {
            // leave it out
        }
    }
}
