package devPilot.backend.services.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import devPilot.backend.services.ai.CodeContextRetriever.Mode;
import devPilot.backend.services.indexing.IndexedFileStore;

@ExtendWith(MockitoExtension.class)
class CodeContextRetrieverTest {

    @Mock VectorStore vectorStore;
    @Mock IndexedFileStore fileStore;

    private CodeContextRetriever retriever;
    private final UUID repoId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        retriever = new CodeContextRetriever(vectorStore, fileStore, new CitationMapper(null), "hybrid");
    }

    private static Document doc(String id, String path, int start) {
        return Document.builder().id(id).text("code in " + path)
                .metadata(Map.of("filePath", path, "language", "java", "startLine", start, "endLine", start + 9))
                .build();
    }

    @Test
    void hybridMergesVectorAndKeywordResults() {
        Document d1 = doc("1", "A.java", 1);
        Document d2 = doc("2", "B.java", 1);
        Document d3 = doc("3", "C.java", 1);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(d1, d2));
        when(fileStore.keywordSearch(eq(repoId.toString()), anyString(), anyInt())).thenReturn(List.of(d3, d1));

        List<Document> result = retriever.search(repoId, "where is GithubApiClient", Mode.HYBRID, 8);

        assertThat(result).extracting(Document::getId).containsExactly("1", "3", "2");
    }

    @Test
    void keywordSearchFailureFallsBackToVectorResults() {
        Document d1 = doc("1", "A.java", 1);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(d1));
        when(fileStore.keywordSearch(any(), any(), anyInt())).thenThrow(new RuntimeException("syntax error"));

        assertThat(retriever.search(repoId, "q", Mode.HYBRID, 8)).containsExactly(d1);
    }

    @Test
    void vectorModeDoesNotRunKeywordSearch() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        retriever.search(repoId, "q", Mode.VECTOR, 5);
        verify(fileStore, never()).keywordSearch(any(), any(), anyInt());
    }

    @Test
    void retrieveBuildsContextAndLineLevelCitations() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc("1", "A.java", 11)));
        when(fileStore.keywordSearch(any(), any(), anyInt())).thenReturn(List.of());

        RetrievedContext ctx = retriever.retrieve(repoId, "question");

        assertThat(ctx.contextText()).contains("code in A.java");
        assertThat(ctx.citations()).singleElement().satisfies(c -> {
            assertThat(c.filePath()).isEqualTo("A.java");
            assertThat(c.startLine()).isEqualTo(11);
            assertThat(c.endLine()).isEqualTo(20);
        });
    }

    @Test
    void retrieveReportsWhenNothingMatches() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        when(fileStore.keywordSearch(any(), any(), anyInt())).thenReturn(List.of());

        assertThat(retriever.retrieve(repoId, "question").contextText()).contains("no matching code chunks");
    }
}
