package devPilot.backend.services.ai;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import devPilot.backend.services.indexing.IndexedFileStore;
import devPilot.backend.services.indexing.KeywordQueryBuilder;
import lombok.extern.slf4j.Slf4j;

/**
 * Finds the code chunks most relevant to a question.
 *
 * HYBRID (default) runs semantic vector search and Postgres full-text keyword search, then merges
 * them with Reciprocal Rank Fusion: embeddings catch meaning ("where do we log users in"), keywords
 * catch exact identifiers ("GithubApiClient"). VECTOR uses embeddings only.
 */
@Service
@Slf4j
public class CodeContextRetriever {

    public enum Mode { VECTOR, HYBRID }

    static final int CANDIDATES_PER_SOURCE = 20;
    private static final String NO_MATCHES = "(no matching code chunks found)";

    private final VectorStore vectorStore;
    private final IndexedFileStore indexedFileStore;
    private final CitationMapper citationMapper;
    private final Mode defaultMode;

    public CodeContextRetriever(
            VectorStore vectorStore,
            IndexedFileStore indexedFileStore,
            CitationMapper citationMapper,
            @Value("${app.rag.retrieval-mode:hybrid}") String mode) {
        this.vectorStore = vectorStore;
        this.indexedFileStore = indexedFileStore;
        this.citationMapper = citationMapper;
        this.defaultMode = Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
    }

    public RetrievedContext retrieve(UUID repositoryId, String question) {
        List<Document> documents = search(repositoryId, question, defaultMode, RagSettings.TOP_K_CHUNKS);
        var citations = documents.stream()
                .map(citationMapper::fromDocument)
                .distinct()
                .toList();
        var contextText = documents.stream()
                .map(Document::getText)
                .collect(Collectors.joining("\n\n---\n\n"));
        if (contextText.isBlank()) {
            contextText = NO_MATCHES;
        }
        return new RetrievedContext(citations, contextText);
    }

    public List<Document> search(UUID repositoryId, String question, Mode mode, int topK) {
        List<Document> semantic = vectorSearch(repositoryId, question, mode == Mode.HYBRID ? CANDIDATES_PER_SOURCE : topK);
        if (mode == Mode.VECTOR) {
            return semantic;
        }
        List<Document> keyword;
        try {
            keyword = indexedFileStore.keywordSearch(repositoryId.toString(),
                    KeywordQueryBuilder.build(question), CANDIDATES_PER_SOURCE);
        } catch (RuntimeException ex) {
            log.warn("Keyword search failed, using vector results only: {}", ex.getMessage());
            keyword = List.of();
        }
        return RrfFusion.fuse(List.of(semantic, keyword), Document::getId, RrfFusion.DEFAULT_K, topK);
    }

    private List<Document> vectorSearch(UUID repositoryId, String question, int topK) {
        var filter = new FilterExpressionBuilder()
                .eq(RagSettings.METADATA_REPO_ID, repositoryId.toString())
                .build();
        var request = SearchRequest.builder()
                .query(question)
                .topK(topK)
                .filterExpression(filter)
                .build();
        return vectorStore.similaritySearch(request);
    }
}
