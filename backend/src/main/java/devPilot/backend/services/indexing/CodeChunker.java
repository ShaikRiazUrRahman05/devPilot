package devPilot.backend.services.indexing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import devPilot.backend.services.ai.RagSettings;

/**
 * Splits a source file into overlapping, line-aligned chunks.
 *
 * Working in whole lines (rather than tokens) means every chunk knows exactly which lines it covers,
 * so answers can cite {@code path:startLine-endLine}. A character cap keeps minified or generated
 * files with very long lines from producing oversized chunks.
 */
@Component
public class CodeChunker {

    public static final String META_FILE_PATH = "filePath";
    public static final String META_LANGUAGE = "language";
    public static final String META_CHUNK_INDEX = "chunkIndex";
    public static final String META_START_LINE = "startLine";
    public static final String META_END_LINE = "endLine";
    public static final String META_FILE_SHA = "fileSha";

    private final int chunkLines;
    private final int overlapLines;
    private final int maxChunkChars;
    private final CodeFileFilter fileFilter;

    public CodeChunker(
            @Value("${app.indexing.chunk-lines:60}") int chunkLines,
            @Value("${app.indexing.chunk-overlap-lines:10}") int overlapLines,
            @Value("${app.indexing.max-chunk-chars:4000}") int maxChunkChars,
            CodeFileFilter fileFilter) {
        if (chunkLines < 1) {
            throw new IllegalArgumentException("chunk-lines must be at least 1");
        }
        this.chunkLines = chunkLines;
        this.overlapLines = Math.max(0, Math.min(overlapLines, chunkLines - 1));
        this.maxChunkChars = Math.max(200, maxChunkChars);
        this.fileFilter = fileFilter;
    }

    public List<Document> chunkFile(String repoId, String filePath, String content, String fileSha) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String language = fileFilter.detectLanguage(filePath);
        String[] lines = content.split("\\R", -1);

        List<Document> chunks = new ArrayList<>();
        int start = 0; // 0-based index of the first line in the current chunk
        while (start < lines.length) {
            int end = start; // exclusive
            int chars = 0;
            while (end < lines.length && end - start < chunkLines) {
                int next = lines[end].length() + 1;
                if (end > start && chars + next > maxChunkChars) {
                    break;
                }
                chars += next;
                end++;
            }

            String body = String.join("\n", java.util.Arrays.copyOfRange(lines, start, end));
            if (body.length() > maxChunkChars) {
                body = body.substring(0, maxChunkChars); // a single huge line
            }
            if (!body.isBlank()) {
                int startLine = start + 1;
                int endLine = end;
                String text = "// File: " + filePath + " (lines " + startLine + "-" + endLine + ")\n" + body;
                chunks.add(new Document(text, metadata(repoId, filePath, language, fileSha,
                        chunks.size(), startLine, endLine)));
            }

            if (end >= lines.length) {
                break;
            }
            int step = Math.max(1, (end - start) - overlapLines);
            start += step;
        }
        return chunks;
    }

    private static Map<String, Object> metadata(String repoId, String filePath, String language, String fileSha,
            int chunkIndex, int startLine, int endLine) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put(RagSettings.METADATA_REPO_ID, repoId);
        metadata.put(META_FILE_PATH, filePath);
        metadata.put(META_LANGUAGE, language);
        metadata.put(META_CHUNK_INDEX, chunkIndex);
        metadata.put(META_START_LINE, startLine);
        metadata.put(META_END_LINE, endLine);
        if (fileSha != null) {
            metadata.put(META_FILE_SHA, fileSha);
        }
        return metadata;
    }
}
