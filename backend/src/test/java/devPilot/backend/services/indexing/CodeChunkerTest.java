package devPilot.backend.services.indexing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import devPilot.backend.services.ai.RagSettings;

class CodeChunkerTest {

    private final CodeFileFilter filter = new CodeFileFilter();

    private static String lines(int n) {
        return IntStream.rangeClosed(1, n).mapToObj(i -> "line " + i).collect(Collectors.joining("\n"));
    }

    @Test
    void emptyOrBlankContentProducesNoChunks() {
        CodeChunker chunker = new CodeChunker(60, 10, 4000, filter);
        assertThat(chunker.chunkFile("r1", "a.java", null, "sha")).isEmpty();
        assertThat(chunker.chunkFile("r1", "a.java", "  \n\n ", "sha")).isEmpty();
    }

    @Test
    void smallFileIsOneChunkCoveringAllLines() {
        CodeChunker chunker = new CodeChunker(60, 10, 4000, filter);
        List<Document> chunks = chunker.chunkFile("r1", "src/A.java", lines(5), "abc123");

        assertThat(chunks).hasSize(1);
        Document d = chunks.get(0);
        assertThat(d.getMetadata())
                .containsEntry(RagSettings.METADATA_REPO_ID, "r1")
                .containsEntry(CodeChunker.META_FILE_PATH, "src/A.java")
                .containsEntry(CodeChunker.META_LANGUAGE, "java")
                .containsEntry(CodeChunker.META_START_LINE, 1)
                .containsEntry(CodeChunker.META_END_LINE, 5)
                .containsEntry(CodeChunker.META_CHUNK_INDEX, 0)
                .containsEntry(CodeChunker.META_FILE_SHA, "abc123");
        assertThat(d.getText()).startsWith("// File: src/A.java (lines 1-5)").contains("line 5");
    }

    @Test
    void largeFileIsSplitIntoOverlappingLineRanges() {
        CodeChunker chunker = new CodeChunker(10, 2, 4000, filter);
        List<Document> chunks = chunker.chunkFile("r1", "a.py", lines(25), "s");

        List<int[]> ranges = chunks.stream()
                .map(c -> new int[] {
                        (int) c.getMetadata().get(CodeChunker.META_START_LINE),
                        (int) c.getMetadata().get(CodeChunker.META_END_LINE) })
                .toList();
        assertThat(ranges).extracting(r -> r[0]).containsExactly(1, 9, 17);
        assertThat(ranges).extracting(r -> r[1]).containsExactly(10, 18, 25);
        // every line is covered and consecutive chunks overlap by 2 lines
        assertThat(ranges.get(1)[0]).isEqualTo(ranges.get(0)[1] - 1);
        assertThat(chunks).extracting(c -> c.getMetadata().get(CodeChunker.META_CHUNK_INDEX))
                .containsExactly(0, 1, 2);
    }

    @Test
    void longLinesAreCappedByCharacterLimit() {
        CodeChunker chunker = new CodeChunker(60, 0, 200, filter);
        String longLine = "x".repeat(150);
        String content = String.join("\n", longLine, longLine, longLine);

        List<Document> chunks = chunker.chunkFile("r1", "min.js", content, "s");

        assertThat(chunks).hasSize(3); // one 150-char line per chunk under a 200-char cap
        assertThat(chunks).allSatisfy(c -> assertThat(c.getText().length()).isLessThan(300));
    }

    @Test
    void singleHugeLineIsTruncatedNotDropped() {
        CodeChunker chunker = new CodeChunker(60, 0, 200, filter);
        List<Document> chunks = chunker.chunkFile("r1", "bundle.js", "y".repeat(5_000), "s");
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).getText()).contains("y".repeat(200)).doesNotContain("y".repeat(201));
    }

    @Test
    void handlesWindowsLineEndings() {
        CodeChunker chunker = new CodeChunker(60, 0, 4000, filter);
        List<Document> chunks = chunker.chunkFile("r1", "a.txt", "a\r\nb\r\nc", "s");
        assertThat(chunks.get(0).getMetadata()).containsEntry(CodeChunker.META_END_LINE, 3);
    }

    @Test
    void omitsShaWhenUnknown() {
        CodeChunker chunker = new CodeChunker(60, 0, 4000, filter);
        Document d = chunker.chunkFile("r1", "a.txt", "hello", null).get(0);
        assertThat(d.getMetadata()).doesNotContainKey(CodeChunker.META_FILE_SHA);
    }

    @Test
    void rejectsInvalidChunkSize() {
        assertThatThrownBy(() -> new CodeChunker(0, 0, 4000, filter))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
