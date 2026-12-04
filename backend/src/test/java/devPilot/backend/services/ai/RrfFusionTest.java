package devPilot.backend.services.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

class RrfFusionTest {

    @Test
    void itemsRankedHighInBothListsComeFirst() {
        List<String> vector = List.of("a", "b", "c");
        List<String> keyword = List.of("b", "d", "a");

        List<String> fused = RrfFusion.fuse(List.of(vector, keyword), Function.identity(), 60, 10);

        assertThat(fused).containsExactly("b", "a", "d", "c");
    }

    @Test
    void respectsLimitAndDeduplicates() {
        List<String> fused = RrfFusion.fuse(List.of(List.of("x", "y"), List.of("x", "z")),
                Function.identity(), 60, 2);
        assertThat(fused).containsExactly("x", "y");
    }

    @Test
    void emptyListFallsBackToTheOther() {
        List<String> fused = RrfFusion.fuse(List.of(List.of("a", "b"), List.of()), Function.identity(), 60, 5);
        assertThat(fused).containsExactly("a", "b");
    }

    @Test
    void keywordOnlyMatchCanOutrankLowVectorResult() {
        // "exact" is 1st in keyword search but missing from vector results; "weak" is 10th in vector only.
        List<String> vector = List.of("v1", "v2", "v3", "v4", "v5", "v6", "v7", "v8", "v9", "weak");
        List<String> keyword = List.of("exact");
        List<String> fused = RrfFusion.fuse(List.of(vector, keyword), Function.identity(), 60, 20);
        assertThat(fused.indexOf("exact")).isLessThan(fused.indexOf("weak"));
    }
}
