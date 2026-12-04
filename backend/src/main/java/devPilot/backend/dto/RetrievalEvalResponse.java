package devPilot.backend.dto;

import java.util.List;

public record RetrievalEvalResponse(int questions, int k, List<ModeResult> results) {

    public record ModeResult(String mode, double hitAt1, double hitAtK, double mrr, long medianLatencyMs,
            List<QuestionResult> perQuestion) {
    }

    /** rank is 1-based; 0 means none of the expected files was retrieved. */
    public record QuestionResult(String question, int rank, List<String> retrievedFiles) {
    }
}
