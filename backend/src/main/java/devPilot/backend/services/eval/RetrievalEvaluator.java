package devPilot.backend.services.eval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import devPilot.backend.dto.RetrievalEvalRequest;
import devPilot.backend.dto.RetrievalEvalResponse;
import devPilot.backend.dto.RetrievalEvalResponse.ModeResult;
import devPilot.backend.dto.RetrievalEvalResponse.QuestionResult;
import devPilot.backend.services.ai.CodeContextRetriever;
import devPilot.backend.services.indexing.CodeChunker;
import lombok.RequiredArgsConstructor;

/**
 * Measures retrieval quality on a labelled question set: for each question, did a chunk from one of
 * the expected files come back, and how high? Reports Hit@1, Hit@k, MRR@k and median latency for
 * vector-only and hybrid search, so changes to retrieval can be compared with numbers.
 */
@Service
@RequiredArgsConstructor
public class RetrievalEvaluator {

    private final CodeContextRetriever retriever;

    public RetrievalEvalResponse evaluate(UUID repositoryId, RetrievalEvalRequest request) {
        int k = request.k() == null ? 5 : Math.max(1, Math.min(request.k(), 20));
        List<ModeResult> results = new ArrayList<>();
        for (CodeContextRetriever.Mode mode : CodeContextRetriever.Mode.values()) {
            results.add(evaluateMode(repositoryId, request.questions(), mode, k));
        }
        return new RetrievalEvalResponse(request.questions().size(), k, results);
    }

    ModeResult evaluateMode(UUID repositoryId, List<RetrievalEvalRequest.Question> questions,
            CodeContextRetriever.Mode mode, int k) {
        int hit1 = 0;
        int hitK = 0;
        double reciprocalRanks = 0;
        List<Long> latencies = new ArrayList<>();
        List<QuestionResult> perQuestion = new ArrayList<>();

        for (RetrievalEvalRequest.Question q : questions) {
            long t0 = System.nanoTime();
            List<Document> docs = retriever.search(repositoryId, q.question(), mode, k);
            latencies.add((System.nanoTime() - t0) / 1_000_000);

            List<String> files = rankedFiles(docs);
            int rank = firstMatch(files, q.expectedFiles()); // 1-based, 0 = miss
            if (rank == 1) {
                hit1++;
            }
            if (rank > 0) {
                hitK++;
                reciprocalRanks += 1.0 / rank;
            }
            perQuestion.add(new QuestionResult(q.question(), rank, files));
        }

        int n = Math.max(1, questions.size());
        return new ModeResult(mode.name(), (double) hit1 / n, (double) hitK / n, reciprocalRanks / n,
                median(latencies), perQuestion);
    }

    /** Distinct file paths in the order their chunks were returned. */
    static List<String> rankedFiles(List<Document> docs) {
        LinkedHashSet<String> files = new LinkedHashSet<>();
        for (Document d : docs) {
            Object path = d.getMetadata().get(CodeChunker.META_FILE_PATH);
            if (path != null) {
                files.add(String.valueOf(path));
            }
        }
        return List.copyOf(files);
    }

    /** 1-based rank of the first file matching any expected path (exact or suffix match), or 0. */
    static int firstMatch(List<String> files, List<String> expected) {
        for (int i = 0; i < files.size(); i++) {
            String f = files.get(i).toLowerCase(Locale.ROOT);
            for (String e : expected) {
                String want = e.toLowerCase(Locale.ROOT).replaceFirst("^/+", "");
                if (f.equals(want) || f.endsWith("/" + want)) {
                    return i + 1;
                }
            }
        }
        return 0;
    }

    static long median(List<Long> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Long> sorted = values.stream().sorted().toList();
        return sorted.get(sorted.size() / 2);
    }
}
