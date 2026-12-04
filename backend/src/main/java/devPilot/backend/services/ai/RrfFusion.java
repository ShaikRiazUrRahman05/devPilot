package devPilot.backend.services.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Reciprocal Rank Fusion: merges ranked lists by summing 1 / (k + rank) for every list an item appears in.
 * It needs no score normalisation, so it can combine vector similarity and keyword ranks directly.
 */
public final class RrfFusion {

    public static final int DEFAULT_K = 60;

    private RrfFusion() {
    }

    public static <T> List<T> fuse(List<List<T>> rankedLists, Function<T, String> idOf, int k, int limit) {
        Map<String, Double> scores = new LinkedHashMap<>();
        Map<String, T> items = new LinkedHashMap<>();
        for (List<T> list : rankedLists) {
            for (int rank = 0; rank < list.size(); rank++) {
                T item = list.get(rank);
                String id = idOf.apply(item);
                scores.merge(id, 1.0 / (k + rank + 1), Double::sum);
                items.putIfAbsent(id, item);
            }
        }
        List<String> ids = new ArrayList<>(scores.keySet());
        ids.sort(Comparator.comparingDouble((String id) -> scores.get(id)).reversed()); // stable: ties keep first-seen order
        return ids.stream().limit(limit).map(items::get).toList();
    }
}
