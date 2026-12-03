package tech.molecules.structurized.ai.query;

import java.util.LinkedHashMap;
import java.util.Map;
import tech.molecules.structurized.ai.model.ChemOperationException;

/** Session-local revision history. Exported documents remain usable after the session ends. */
final class InMemoryQueryRepository {
    private final Map<String, Map<Long, QuerySnapshot>> queries = new LinkedHashMap<>();
    private int nextId = 1;

    String nextId() { return "q" + nextId++; }
    void publish(QuerySnapshot snapshot) {
        queries.computeIfAbsent(snapshot.id(), ignored -> new LinkedHashMap<>()).put(snapshot.revision(), snapshot);
    }
    QuerySnapshot get(String id, long revision) {
        var history = queries.get(id);
        if (history == null || !history.containsKey(revision))
            throw new ChemOperationException("query_not_found", "Unknown query revision: " + id + "/r" + revision);
        return history.get(revision);
    }
    long latest(String id) {
        var history = queries.get(id);
        if (history == null) throw new ChemOperationException("query_not_found", "Unknown query: " + id);
        return history.size();
    }
}
