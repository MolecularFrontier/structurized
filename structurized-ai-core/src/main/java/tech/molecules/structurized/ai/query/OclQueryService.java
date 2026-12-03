package tech.molecules.structurized.ai.query;

import com.actelion.research.chem.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import tech.molecules.structurized.ai.model.ChemOperationException;
import tech.molecules.structurized.ai.query.QueryModels.*;
import static tech.molecules.structurized.ai.query.QueryFeatureCompiler.*;

/** Native OCL authoring, independent of Prism sessions and Hyperspace infrastructure. */
public final class OclQueryService {
    private final InMemoryQueryRepository repository = new InMemoryQueryRepository();
    private final QueryFeatureCompiler compiler = new QueryFeatureCompiler();
    private final OclQueryInspector inspector = new OclQueryInspector();
    private static final ScheduledExecutorService TIMEOUTS = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ocl-query-test-timeouts"); t.setDaemon(true); return t;
    });

    public synchronized Inspection create(CreateRequest request) {
        require(request != null, "invalid_arguments", "Request is required");
        var graph = compiler.parse(request.input());
        // Publish only after compilation and inspection both succeed.
        String id = repository.nextId();
        QuerySnapshot snapshot = compiler.compile(id, 1, name(request.name()), null, graph, request.atomConstraints(), request.bondConstraints(), true);
        snapshot = new QuerySnapshot(snapshot.id(), snapshot.revision(), snapshot.name(), snapshot.parent(), snapshot.idcode(), snapshot.coordinates(), snapshot.origins(),
                new Authoring(request.input(), request.atomConstraints(), request.bondConstraints()));
        Inspection result = inspector.inspect(snapshot);
        repository.publish(snapshot);
        return result;
    }

    public synchronized Inspection inspect(String queryId, long revision) { return inspector.inspect(repository.get(queryId, revision)); }

    public synchronized Inspection edit(EditRequest request) {
        require(request != null, "invalid_arguments", "Request is required");
        require(request.baseRevision() == repository.latest(request.queryId()), "stale_query_reference", "Edit the latest query revision; inspect it first or create a branch by importing an earlier portable document");
        require((request.atomConstraints() != null && !request.atomConstraints().isEmpty()) || (request.bondConstraints() != null && !request.bondConstraints().isEmpty()),
                "invalid_arguments", "At least one constraint is required");
        QuerySnapshot base = repository.get(request.queryId(), request.baseRevision());
        QuerySnapshot changed = compiler.compile(base.id(), base.revision() + 1, request.name() == null ? base.name() : name(request.name()),
                new Source(base.id(), base.revision()), compiler.decode(base), request.atomConstraints(), request.bondConstraints(), false);
        Inspection result = inspector.inspect(changed);
        repository.publish(changed);
        return result;
    }

    public TestResult test(String queryId, long revision, List<Example> examples, boolean includeAtomMappings) {
        QuerySnapshot snapshot;
        synchronized (this) { snapshot = repository.get(queryId, revision); }
        require(examples != null && !examples.isEmpty() && examples.size() <= 50, "query_limit_exceeded", "Supply 1–50 example molecules");
        StereoMolecule query = compiler.decode(snapshot).molecule();
        List<ExampleResult> results = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        for (Example example : examples) {
            require(example != null, "invalid_arguments", "examples must contain objects");
            try {
                long remaining = deadline - System.nanoTime();
                require(remaining > 0, "query_test_timeout", "The example batch exceeded its ten-second matching budget");
                require(example.smiles() != null && !example.smiles().isBlank() && example.smiles().length() <= MAX_TEXT, "invalid_structure", "Example SMILES is missing or too large");
                StereoMolecule molecule = new StereoMolecule();
                new SmilesParser().parse(molecule, example.smiles());
                require(molecule.getAtoms() > 0 && molecule.getAtoms() <= 512, "query_limit_exceeded", "Example must contain 1–512 atoms");
                SSSearcher searcher = new SSSearcher(); searcher.setMol(query, molecule);
                AtomicBoolean expired = new AtomicBoolean();
                ScheduledFuture<?> timer = TIMEOUTS.schedule(() -> { expired.set(true); searcher.stop(); }, Math.min(TimeUnit.SECONDS.toNanos(2), remaining), TimeUnit.NANOSECONDS);
                boolean matches;
                try { matches = searcher.findFragmentInMolecule(SSSearcher.cCountModeFirstMatch, SSSearcher.cDefaultMatchMode) != 0; }
                finally { timer.cancel(false); }
                require(!expired.get(), "query_test_timeout", "Example matching exceeded two seconds");
                List<AtomMatch> mapping = new ArrayList<>();
                if (matches && includeAtomMappings) {
                    int[] match = searcher.getMatchList().getFirst();
                    for (int a = 0; a < match.length; a++) mapping.add(new AtomMatch(OclQueryInspector.atomRef(snapshot, a), match[a]));
                }
                results.add(new ExampleResult(example.label(), example.smiles(), example.expected(), matches,
                        example.expected() == null ? null : example.expected() == matches, List.copyOf(mapping), null, null));
            } catch (Exception e) {
                results.add(new ExampleResult(example.label(), example.smiles(), example.expected(), null, false, List.of(),
                        e instanceof ChemOperationException c ? c.code() : "invalid_structure", e.getMessage()));
            }
        }
        return new TestResult(queryId, revision, inspector.inspect(snapshot).portableQuery().semanticDigest(),
                results.stream().allMatch(r -> r.errorCode() == null && !Boolean.FALSE.equals(r.expectationPassed())), List.copyOf(results));
    }

    private static String name(String value) {
        String result = value == null || value.isBlank() ? "Untitled query" : value.trim();
        require(result.length() <= 200, "invalid_arguments", "Query name must be at most 200 characters"); return result;
    }
}
