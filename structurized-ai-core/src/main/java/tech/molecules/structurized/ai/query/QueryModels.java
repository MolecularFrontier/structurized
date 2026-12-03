package tech.molecules.structurized.ai.query;

import java.util.List;

/** Transport-independent contracts. All atom references belong to an immutable revision. */
public final class QueryModels {
    private QueryModels() {}

    public record Input(String format, String value, String coordinates, PortableQuery document) {}
    public record Elements(String mode, List<String> symbols) {
        public Elements { symbols = copy(symbols); }
    }
    public record AtomConstraint(List<Integer> inputAtoms, List<Integer> atomMaps, List<String> atoms,
                                 Elements elements, String additionalSubstitution, String ring,
                                 String aromaticity, Boolean matchStereo) {
        public AtomConstraint { inputAtoms = copy(inputAtoms); atomMaps = copy(atomMaps); atoms = copy(atoms); }
    }
    public record BondConstraint(List<String> bonds, List<List<Integer>> inputAtomPairs,
                                 List<List<Integer>> atomMapPairs, List<List<String>> atomPairs,
                                 List<String> types, String ring, String aromaticity, Boolean matchStereo) {
        public BondConstraint { bonds = copy(bonds); types = copy(types); inputAtomPairs = pairs(inputAtomPairs); atomMapPairs = pairs(atomMapPairs); atomPairs = pairs(atomPairs); }
    }
    public record CreateRequest(String name, Input input, List<AtomConstraint> atomConstraints,
                                List<BondConstraint> bondConstraints) {}
    public record EditRequest(String queryId, long baseRevision, String name,
                              List<AtomConstraint> atomConstraints, List<BondConstraint> bondConstraints) {}
    public record Source(String queryId, long revision) {}
    public record PortableQuery(String schema, Source source, String oclVersion, boolean fragment,
                                String idcode, String coordinates, String matchingProfile,
                                List<String> requiredFeatures, String semanticDigest) {
        public PortableQuery { requiredFeatures = copy(requiredFeatures); }
    }
    public record Authoring(Input input, List<AtomConstraint> atomConstraints, List<BondConstraint> bondConstraints) {
        public Authoring { atomConstraints = copy(atomConstraints); bondConstraints = copy(bondConstraints); }
    }
    public record Atom(String ref, int index, Integer inputIndex, Integer atomMap, Elements elements,
                       int charge, int isotope, int radicalState, int abnormalValence,
                       String additionalSubstitution, int queryNeighbours,
                       String ring, boolean graphRing, List<Integer> allowedRingBondCounts, String aromaticity, boolean graphAromatic,
                       boolean matchStereo, List<Integer> allowedHydrogenCounts, String featuresHex) {}
    public record Bond(String ref, int index, String atom1, String atom2, String graphType,
                       List<String> types, String ring, boolean graphRing, String aromaticity,
                       boolean graphAromatic, boolean matchStereo, String featuresHex) {}
    public record Inspection(String queryId, long revision, String name, Source parent,
                             PortableQuery portableQuery, List<Atom> atoms, List<Bond> bonds,
                             List<String> warnings, Authoring authoring) {}
    public record Example(String label, String smiles, Boolean expected) {}
    public record ExampleResult(String label, String smiles, Boolean expected, Boolean matches,
                                Boolean expectationPassed, List<AtomMatch> atomMapping,
                                String errorCode, String message) {}
    public record AtomMatch(String queryAtom, int targetAtom) {}
    public record TestResult(String queryId, long revision, String semanticDigest,
                             boolean expectationsPassed, List<ExampleResult> examples) {}

    private static <T> List<T> copy(List<T> values) { return values == null ? null : List.copyOf(values); }
    private static <T> List<List<T>> pairs(List<List<T>> values) { return values == null ? null : values.stream().map(QueryModels::copy).toList(); }
}
