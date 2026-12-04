package devPilot.backend.services.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;

import devPilot.backend.dto.RetrievalEvalRequest;
import devPilot.backend.dto.RetrievalEvalResponse;
import devPilot.backend.dto.RetrievalEvalResponse.ModeResult;
import devPilot.backend.services.ai.CodeContextRetriever;
import devPilot.backend.services.ai.CodeContextRetriever.Mode;

@ExtendWith(MockitoExtension.class)
class RetrievalEvaluatorTest {

    @Mock CodeContextRetriever retriever;
    @InjectMocks RetrievalEvaluator evaluator;

    private final UUID repoId = UUID.randomUUID();

    private static Document file(String path) {
        return new Document("x", Map.of("filePath", path));
    }

    @Test
    void computesHitRatesAndMrrPerMode() {
        var questions = List.of(
                new RetrievalEvalRequest.Question("q1", List.of("src/A.java")),
                new RetrievalEvalRequest.Question("q2", List.of("C.java")));
        when(retriever.search(eq(repoId), eq("q1"), eq(Mode.VECTOR), anyInt()))
                .thenReturn(List.of(file("src/B.java"), file("src/A.java")));   // rank 2
        when(retriever.search(eq(repoId), eq("q2"), eq(Mode.VECTOR), anyInt()))
                .thenReturn(List.of(file("src/A.java")));                       // miss
        when(retriever.search(eq(repoId), eq("q1"), eq(Mode.HYBRID), anyInt()))
                .thenReturn(List.of(file("src/A.java")));                       // rank 1
        when(retriever.search(eq(repoId), eq("q2"), eq(Mode.HYBRID), anyInt()))
                .thenReturn(List.of(file("lib/C.java"), file("src/A.java")));   // rank 1 (suffix match)

        RetrievalEvalResponse res = evaluator.evaluate(repoId, new RetrievalEvalRequest(questions, 5));

        assertThat(res.questions()).isEqualTo(2);
        assertThat(res.k()).isEqualTo(5);
        ModeResult vector = res.results().get(0);
        ModeResult hybrid = res.results().get(1);
        assertThat(vector.mode()).isEqualTo("VECTOR");
        assertThat(vector.hitAt1()).isZero();
        assertThat(vector.hitAtK()).isCloseTo(0.5, within(1e-9));
        assertThat(vector.mrr()).isCloseTo(0.25, within(1e-9));
        assertThat(hybrid.hitAt1()).isEqualTo(1.0);
        assertThat(hybrid.mrr()).isEqualTo(1.0);
        assertThat(vector.perQuestion()).extracting(RetrievalEvalResponse.QuestionResult::rank).containsExactly(2, 0);
    }

    @Test
    void defaultsKToFiveAndClampsIt() {
        when(retriever.search(eq(repoId), eq("q"), eq(Mode.VECTOR), eq(20))).thenReturn(List.of());
        when(retriever.search(eq(repoId), eq("q"), eq(Mode.HYBRID), eq(20))).thenReturn(List.of());
        var req = new RetrievalEvalRequest(List.of(new RetrievalEvalRequest.Question("q", List.of("A"))), 99);
        assertThat(evaluator.evaluate(repoId, req).k()).isEqualTo(20);
    }

    @Test
    void rankedFilesAreDistinctAndOrdered() {
        List<String> files = RetrievalEvaluator.rankedFiles(
                List.of(file("a.java"), file("b.java"), file("a.java"), new Document("no path")));
        assertThat(files).containsExactly("a.java", "b.java");
    }

    @Test
    void matchesExactOrPathSuffixCaseInsensitively() {
        List<String> files = List.of("backend/src/Main.java", "README.md");
        assertThat(RetrievalEvaluator.firstMatch(files, List.of("main.java"))).isEqualTo(1);
        assertThat(RetrievalEvaluator.firstMatch(files, List.of("/README.md"))).isEqualTo(2);
        assertThat(RetrievalEvaluator.firstMatch(files, List.of("in.java"))).isZero(); // not a path suffix
    }

    @Test
    void medianOfLatencies() {
        assertThat(RetrievalEvaluator.median(List.of(5L, 1L, 9L))).isEqualTo(5L);
        assertThat(RetrievalEvaluator.median(List.of())).isZero();
    }
}
