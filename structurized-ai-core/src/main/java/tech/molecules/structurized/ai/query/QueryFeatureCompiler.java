package tech.molecules.structurized.ai.query;

import com.actelion.research.chem.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import tech.molecules.structurized.ai.model.ChemOperationException;
import tech.molecules.structurized.ai.query.QueryModels.*;
import tech.molecules.structurized.ai.query.QuerySnapshot.Origin;

final class QueryFeatureCompiler {
    static final int MAX_ATOMS = 256;
    static final int MAX_TEXT = 16_384;
    static final long ATOM_FEATURES = Molecule.cAtomQFAny | Molecule.cAtomQFAromatic | Molecule.cAtomQFNotAromatic
            | Molecule.cAtomQFRingState | Molecule.cAtomQFNoMoreNeighbours | Molecule.cAtomQFMoreNeighbours
            | Molecule.cAtomQFMatchStereo | Molecule.cAtomQFHydrogen;
    static final int BOND_FEATURES = Molecule.cBondQFAllBondTypes | Molecule.cBondQFRingState
            | Molecule.cBondQFAromState | Molecule.cBondQFMatchStereo;
    private static final long CHAIN = Molecule.cAtomQFNot2RingBonds | Molecule.cAtomQFNot3RingBonds | Molecule.cAtomQFNot4RingBonds;
    record Graph(StereoMolecule molecule, List<Origin> origins) {}

    Graph parse(Input input) {
        require(input != null, "invalid_structure", "input is required");
        String format = input.format() == null ? "smiles" : input.format();
        if (format.equals("portable")) {
            require(input.value() == null && input.coordinates() == null, "invalid_arguments", "Portable input uses document only");
            OclQueryInspector.validatePortable(input.document());
            Graph parsed = parse(new Input("idcode", input.document().idcode(), input.document().coordinates(), null));
            var snapshot = compile("import", 1, "import", null, parsed, null, null, true);
            PortableQuery actual = new OclQueryInspector().inspect(snapshot).portableQuery();
            require(actual.semanticDigest().equals(input.document().semanticDigest()) && actual.requiredFeatures().equals(input.document().requiredFeatures()),
                    "invalid_query_document", "Portable IDCode must be canonical and required_features must describe its graph");
            return parsed;
        }
        require(input.document() == null, "invalid_arguments", "input.document is only allowed for format portable");
        require(input.coordinates() == null || format.equals("idcode"), "invalid_arguments", "input.coordinates is only allowed with IDCode input; MOL carries its own coordinates");
        require(input.value() != null && !input.value().isBlank() && input.value().length() <= MAX_TEXT,
                "invalid_structure", "input.value must contain 1–" + MAX_TEXT + " characters");
        require(input.coordinates() == null || input.coordinates().length() <= MAX_TEXT,
                "query_limit_exceeded", "input.coordinates is too long");
        try {
            StereoMolecule mol;
            List<Origin> origins = new ArrayList<>();
            if (format.equals("smiles") || format.equals("smarts")) {
                require(!input.value().contains("$("), "unsupported_query_feature", "Recursive SMARTS are not supported in query schema v1");
                TrackedMolecule tracked = new TrackedMolecule();
                int mode = format.equals("smarts") ? SmilesParser.SMARTS_MODE_IS_SMARTS : SmilesParser.SMARTS_MODE_IS_SMILES;
                SmilesParser parser = new SmilesParser(mode | SmilesParser.MODE_CREATE_SMARTS_WARNING | SmilesParser.MODE_NO_CACTUS_SYNTAX);
                parser.parse(tracked, input.value().getBytes(StandardCharsets.UTF_8), false, true);
                require(parser.getSmartsWarning().isBlank(), "unresolved_smarts_feature", "input.value: " + parser.getSmartsWarning());
                tracked.setFragment(true);
                tracked.ensureHelperArrays(Molecule.cHelperCIP);
                Set<Integer> labels = new HashSet<>();
                for (int a = 0; a < tracked.getAtoms(); a++) {
                    int marker = tracked.getAtomMapNo(a);
                    Integer label = tracked.originalMaps.get(marker);
                    if (label != null && label > 0) require(labels.add(label), "invalid_atom_reference", "Duplicate atom-map label: " + label);
                    origins.add(new Origin(marker == 0 ? null : marker - 1, label == null || label == 0 ? null : label, elements(tracked, a)));
                }
                for (int a = 0; a < tracked.getAllAtoms(); a++) tracked.clearMap(a);
                mol = tracked;
            } else if (format.equals("idcode")) {
                mol = new IDCodeParser(false).getCompactMolecule(input.value(), input.coordinates());
            } else if (format.equals("mol")) {
                mol = new StereoMolecule();
                require(new MolfileParser().parse(mol, input.value()), "invalid_structure", "Invalid MOL input");
            } else throw error("invalid_arguments", "input.format must be smiles, smarts, idcode, mol, or portable");
            require(mol != null, "invalid_structure", "Could not decode input");
            mol.setFragment(true);
            mol.ensureHelperArrays(Molecule.cHelperCIP);
            if (origins.isEmpty()) for (int a = 0; a < mol.getAtoms(); a++)
                origins.add(new Origin(null, mol.getAtomMapNo(a) == 0 ? null : mol.getAtomMapNo(a), elements(mol, a)));
            validate(mol);
            return new Graph(mol, origins);
        } catch (ChemOperationException e) { throw e; }
        catch (Exception e) { throw new ChemOperationException("invalid_structure", "input.value: " + e.getMessage(), e); }
    }

    Graph decode(QuerySnapshot snapshot) {
        var mol = new IDCodeParser(false).getCompactMolecule(snapshot.idcode(), snapshot.coordinates());
        mol.setFragment(true);
        mol.ensureHelperArrays(Molecule.cHelperCIP);
        return new Graph(mol, snapshot.origins());
    }

    QuerySnapshot compile(String id, long revision, String name, Source parent, Graph graph,
                          List<AtomConstraint> atoms, List<BondConstraint> bonds, boolean creation) {
        StereoMolecule m = graph.molecule();
        require(size(atoms) + size(bonds) <= 128, "query_limit_exceeded", "At most 128 constraint groups");
        Set<String> assigned = new HashSet<>();
        if (atoms != null) for (AtomConstraint c : atoms) {
            require(c != null, "invalid_arguments", "atom_constraints must contain objects");
            require(c.elements() != null || c.additionalSubstitution() != null || c.ring() != null || c.aromaticity() != null || c.matchStereo() != null,
                    "invalid_arguments", "Atom constraint has no features");
            for (int a : selectAtoms(c, graph, id, revision - (creation ? 0 : 1), creation)) {
                if (c.elements() != null) {
                    unique(assigned, "a" + a + ":elements");
                    require(!"original".equals(c.elements().mode()) || c.elements().symbols() == null || c.elements().symbols().isEmpty(),
                            "invalid_arguments", "elements.mode original takes no symbols; it restores the imported identity");
                    Elements e = c.elements().mode() != null && c.elements().mode().equals("original") ? graph.origins().get(a).originalElements() : c.elements();
                    applyElements(m, a, e);
                }
                if (c.additionalSubstitution() != null) {
                    unique(assigned, "a" + a + ":substitution");
                    long flag = switch (c.additionalSubstitution()) {
                        case "allowed" -> 0;
                        case "required" -> Molecule.cAtomQFMoreNeighbours;
                        case "forbidden" -> Molecule.cAtomQFNoMoreNeighbours;
                        default -> throw error("invalid_arguments", "additional_substitution must be allowed, required, or forbidden");
                    };
                    m.setAtomQueryFeature(a, Molecule.cAtomQFMoreNeighbours | Molecule.cAtomQFNoMoreNeighbours, false);
                    m.setAtomQueryFeature(a, flag, true);
                }
                if (c.ring() != null) {
                    unique(assigned, "a" + a + ":ring");
                    long flag = switch (c.ring()) { case "any" -> 0; case "ring" -> Molecule.cAtomQFNotChain; case "chain" -> CHAIN;
                        default -> throw error("invalid_arguments", "Atom ring must be any, ring, or chain"); };
                    m.setAtomQueryFeature(a, Molecule.cAtomQFRingState, false); m.setAtomQueryFeature(a, flag, true);
                }
                if (c.aromaticity() != null) {
                    unique(assigned, "a" + a + ":aromaticity");
                    long flag = atomAromaticity(c.aromaticity());
                    m.setAtomQueryFeature(a, Molecule.cAtomQFAromState, false); m.setAtomQueryFeature(a, flag, true);
                }
                if (c.matchStereo() != null) {
                    unique(assigned, "a" + a + ":stereo");
                    require(!c.matchStereo() || m.getAtomParity(a) == Molecule.cAtomParity1 || m.getAtomParity(a) == Molecule.cAtomParity2,
                            "conflicting_constraints", "Stereo matching requires a defined atom configuration");
                    m.setAtomQueryFeature(a, Molecule.cAtomQFMatchStereo, c.matchStereo());
                }
            }
        }
        if (bonds != null) for (BondConstraint c : bonds) {
            require(c != null, "invalid_arguments", "bond_constraints must contain objects");
            require(c.types() != null || c.ring() != null || c.aromaticity() != null || c.matchStereo() != null,
                    "invalid_arguments", "Bond constraint has no features");
            for (int b : selectBonds(c, graph, id, revision - (creation ? 0 : 1), creation)) {
                if (c.types() != null) {
                    unique(assigned, "b" + b + ":types");
                    require(!c.types().isEmpty(), "invalid_arguments", "types must not be empty");
                    int mask = 0;
                    for (String type : c.types()) mask |= bondType(type);
                    m.setBondQueryFeature(b, Molecule.cBondQFAllBondTypes, false);
                    m.setBondQueryFeature(b, mask, true); m.adaptBondTypeToQueryFeatures(b);
                }
                if (c.ring() != null) {
                    unique(assigned, "b" + b + ":ring");
                    int flag = switch(c.ring()) { case "any" -> 0; case "ring" -> Molecule.cBondQFRing; case "chain" -> Molecule.cBondQFNotRing;
                        default -> throw error("invalid_arguments", "Bond ring must be any, ring, or chain"); };
                    m.setBondQueryFeature(b, Molecule.cBondQFRingState, false); m.setBondQueryFeature(b, flag, true);
                }
                if (c.aromaticity() != null) {
                    unique(assigned, "b" + b + ":aromaticity");
                    int flag = switch(c.aromaticity()) { case "any" -> 0; case "aromatic" -> Molecule.cBondQFAromatic; case "nonaromatic" -> Molecule.cBondQFNotAromatic;
                        default -> throw error("invalid_arguments", "aromaticity must be any, aromatic, or nonaromatic"); };
                    m.setBondQueryFeature(b, Molecule.cBondQFAromState, false); m.setBondQueryFeature(b, flag, true);
                }
                if (c.matchStereo() != null) {
                    unique(assigned, "b" + b + ":stereo");
                    require(!c.matchStereo() || m.getBondParity(b) == Molecule.cBondParityEor1 || m.getBondParity(b) == Molecule.cBondParityZor2,
                            "conflicting_constraints", "Stereo matching requires a defined bond configuration");
                    m.setBondQueryFeature(b, Molecule.cBondQFMatchStereo, c.matchStereo());
                }
            }
        }
        validate(m);
        Canonizer canonizer = new Canonizer(m);
        String idcode = canonizer.getIDCode();
        List<Origin> canonicalOrigins = Arrays.stream(canonizer.getGraphAtoms()).mapToObj(graph.origins()::get).toList();
        boolean hasCoordinates = false;
        for (int a = 0; a < m.getAtoms(); a++) hasCoordinates |= m.getAtomX(a) != 0 || m.getAtomY(a) != 0 || m.getAtomZ(a) != 0;
        return new QuerySnapshot(id, revision, name, parent, idcode, hasCoordinates ? canonizer.getEncodedCoordinates() : "", canonicalOrigins, new Authoring(null, atoms, bonds));
    }

    static void validate(StereoMolecule m) {
        m.ensureHelperArrays(Molecule.cHelperCIP);
        require(m.getAtoms() > 0 && m.getAtoms() <= MAX_ATOMS, "query_limit_exceeded", "Query must contain 1–" + MAX_ATOMS + " search atoms");
        require(m.getFragmentNumbers(new int[m.getAllAtoms()], false, true) == 1, "unsupported_query_feature", "Query schema v1 requires a connected graph");
        for (int a = 0; a < m.getAtoms(); a++) {
            long f = m.getAtomQueryFeatures(a);
            require((f & ~ATOM_FEATURES) == 0, "unsupported_query_feature", "Atom " + a + " contains unsupported OCL feature bits: " + Long.toHexString(f & ~ATOM_FEATURES));
            require((f & Molecule.cAtomQFRingState) != Molecule.cAtomQFRingState && (f & Molecule.cAtomQFHydrogen) != Molecule.cAtomQFHydrogen,
                    "conflicting_constraints", "Atom " + a + " excludes every native ring or hydrogen-count state");
            require((f & Molecule.cAtomQFAromState) != (Molecule.cAtomQFAromatic | Molecule.cAtomQFNotAromatic), "conflicting_constraints", "Conflicting atom aromaticity at " + a);
            require((f & (Molecule.cAtomQFMoreNeighbours | Molecule.cAtomQFNoMoreNeighbours)) != (Molecule.cAtomQFMoreNeighbours | Molecule.cAtomQFNoMoreNeighbours),
                    "conflicting_constraints", "Conflicting substitution constraints at " + a);
            require(!m.isRingAtom(a) || (f & CHAIN) != CHAIN, "conflicting_constraints", "Atom " + a + " is in the query ring graph and cannot be chain-only");
            require(!m.isAromaticAtom(a) || (f & Molecule.cAtomQFNotAromatic) == 0, "conflicting_constraints", "Atom " + a + " belongs to the aromatic query graph");
        }
        for (int b = 0; b < m.getBonds(); b++) {
            int f = m.getBondQueryFeatures(b);
            require((f & ~BOND_FEATURES) == 0, "unsupported_query_feature", "Bond " + b + " contains unsupported OCL query features (bridges are deferred)");
            require((f & Molecule.cBondQFRingState) != Molecule.cBondQFRingState && (f & Molecule.cBondQFAromState) != Molecule.cBondQFAromState,
                    "conflicting_constraints", "Conflicting bond predicates at " + b);
            require(!m.isRingBond(b) || (f & Molecule.cBondQFNotRing) == 0, "conflicting_constraints", "Bond " + b + " is in the query ring graph");
            require(!m.isAromaticBond(b) || (f & Molecule.cBondQFNotAromatic) == 0, "conflicting_constraints", "Bond " + b + " belongs to the aromatic query graph");
        }
    }

    private List<Integer> selectAtoms(AtomConstraint c, Graph g, String id, long rev, boolean creation) {
        int selectors = (c.inputAtoms() == null ? 0 : 1) + (c.atomMaps() == null ? 0 : 1) + (c.atoms() == null ? 0 : 1);
        require(selectors == 1, "invalid_atom_reference", "Use exactly one of input_atoms, atom_maps, or atoms");
        List<Integer> out = new ArrayList<>();
        if (c.atoms() != null) for (String ref : c.atoms()) out.add(reference(ref, id, rev, "a", g.molecule().getAtoms(), creation));
        else for (Integer key : c.inputAtoms() != null ? c.inputAtoms() : c.atomMaps()) {
            require(key != null && key >= 0, "invalid_atom_reference", "Atom selector must be a nonnegative integer");
            int found = -1;
            for (int a = 0; a < g.origins().size(); a++) if (Objects.equals(key, c.inputAtoms() != null ? g.origins().get(a).inputIndex() : g.origins().get(a).atomMap())) found = a;
            require(found >= 0, "invalid_atom_reference", "Unknown or normalized-away " + (c.inputAtoms() != null ? "input atom " : "atom map ") + key);
            out.add(found);
        }
        require(!out.isEmpty() && out.size() <= MAX_ATOMS, "invalid_atom_reference", "Supply 1–" + MAX_ATOMS + " atom selectors");
        return out.stream().distinct().toList();
    }

    private List<Integer> selectBonds(BondConstraint c, Graph g, String id, long rev, boolean creation) {
        int selectors = (c.bonds() == null ? 0 : 1) + (c.inputAtomPairs() == null ? 0 : 1) + (c.atomMapPairs() == null ? 0 : 1) + (c.atomPairs() == null ? 0 : 1);
        require(selectors == 1, "invalid_bond_reference", "Use exactly one bond selector category");
        List<Integer> out = new ArrayList<>();
        if (c.bonds() != null) for (String ref : c.bonds()) out.add(reference(ref, id, rev, "b", g.molecule().getBonds(), creation));
        else {
            List<? extends List<?>> pairs = c.inputAtomPairs() != null ? c.inputAtomPairs() : c.atomMapPairs() != null ? c.atomMapPairs() : c.atomPairs();
            for (List<?> pair : pairs) {
                require(pair != null && pair.size() == 2, "invalid_bond_reference", "Each bond endpoint pair must contain two atoms");
                AtomConstraint ac = new AtomConstraint(c.inputAtomPairs() != null ? List.of((Integer)pair.get(0), (Integer)pair.get(1)) : null,
                        c.atomMapPairs() != null ? List.of((Integer)pair.get(0), (Integer)pair.get(1)) : null,
                        c.atomPairs() != null ? List.of((String)pair.get(0), (String)pair.get(1)) : null, null, null, null, null, null);
                List<Integer> endpoints = selectAtoms(ac, g, id, rev, creation);
                require(endpoints.size() == 2, "invalid_bond_reference", "Bond endpoints must differ");
                int b = g.molecule().getBond(endpoints.get(0), endpoints.get(1));
                require(b >= 0, "invalid_bond_reference", "No graph bond connects the selected atoms"); out.add(b);
            }
        }
        require(!out.isEmpty() && out.size() <= 512, "invalid_bond_reference", "Supply 1–512 bond selectors");
        return out.stream().distinct().toList();
    }

    private static int reference(String ref, String id, long rev, String kind, int count, boolean creation) {
        String prefix = id + "/r" + rev + "/" + kind;
        require(!creation && ref != null && ref.startsWith(prefix), "stale_query_reference", "Use references returned by inspection of " + id + "/r" + rev);
        try { int index = Integer.parseInt(ref.substring(prefix.length())); require(index >= 0 && index < count, "invalid_atom_reference", "Reference outside graph: " + ref); return index; }
        catch (NumberFormatException e) { throw error("invalid_atom_reference", "Invalid reference: " + ref); }
    }

    static Elements elements(StereoMolecule m, int a) {
        int[] list = m.getAtomList(a);
        boolean any = (m.getAtomQueryFeatures(a) & Molecule.cAtomQFAny) != 0;
        return new Elements(list == null ? (any ? "any" : "include") : (any ? "exclude" : "include"),
                list == null ? (any ? List.of() : List.of(Molecule.cAtomLabel[m.getAtomicNo(a)])) : Arrays.stream(list).mapToObj(z -> Molecule.cAtomLabel[z]).toList());
    }
    private static void applyElements(StereoMolecule m, int a, Elements e) {
        require(e.mode() != null && Set.of("any", "include", "exclude").contains(e.mode()), "invalid_arguments", "elements.mode must be original, any, include, or exclude");
        List<String> symbols = e.symbols() == null ? List.of() : e.symbols();
        require(e.mode().equals("any") ? symbols.isEmpty() : !symbols.isEmpty() && symbols.size() <= 32, "invalid_arguments", "Element lists require 1–32 symbols; any takes no symbols");
        int[] values = symbols.stream().mapToInt(symbol -> {
            require(symbol != null, "invalid_arguments", "Element symbol cannot be null");
            require(!symbol.equals("H"), "unsupported_query_feature", "Hydrogen element alternatives are unsupported; use SMARTS hydrogen-count constraints");
            for (int z = 2; z <= 118; z++) if (symbol.equals(Molecule.cAtomLabel[z])) return z;
            throw error("invalid_arguments", "Unknown element symbol: " + symbol);
        }).distinct().sorted().toArray();
        m.setAtomList(a, null); m.setAtomQueryFeature(a, Molecule.cAtomQFAny, false);
        if (e.mode().equals("any")) m.setAtomQueryFeature(a, Molecule.cAtomQFAny, true);
        else if (values.length == 1 && e.mode().equals("include")) m.setAtomicNo(a, values[0]);
        else m.setAtomList(a, values, e.mode().equals("exclude"));
    }
    static int bondType(String type) {
        if (type == null) throw error("invalid_arguments", "Bond type cannot be null");
        return switch(type) {
            case "single" -> Molecule.cBondTypeSingle; case "double" -> Molecule.cBondTypeDouble; case "triple" -> Molecule.cBondTypeTriple;
            case "delocalized" -> Molecule.cBondTypeDelocalized; case "metal_ligand" -> Molecule.cBondTypeMetalLigand;
            case "quadruple" -> Molecule.cBondTypeQuadruple; case "quintuple" -> Molecule.cBondTypeQuintuple; case "any" -> Molecule.cBondQFAllBondTypes;
            default -> throw error("invalid_arguments", "Unknown bond type: " + type);
        };
    }
    private static long atomAromaticity(String state) {
        return switch(state) { case "any" -> 0; case "aromatic" -> Molecule.cAtomQFAromatic; case "nonaromatic" -> Molecule.cAtomQFNotAromatic;
            default -> throw error("invalid_arguments", "aromaticity must be any, aromatic, or nonaromatic"); };
    }
    private static int size(List<?> values) { return values == null ? 0 : values.size(); }
    private static void unique(Set<String> assigned, String key) { require(assigned.add(key), "conflicting_constraints", "Feature assigned more than once: " + key); }
    static void require(boolean condition, String code, String message) { if (!condition) throw error(code, message); }
    static ChemOperationException error(String code, String message) { return new ChemOperationException(code, message); }

    /** Parser-assigned map numbers are replaced temporarily with token ordinals, which OCL carries
     * through hydrogen reordering. Original user labels are retained separately and restored as metadata. */
    private static final class TrackedMolecule extends StereoMolecule {
        private final Map<Integer, Integer> originalMaps = new HashMap<>();
        private int tokens;
        @Override public void setAtomMapNo(int atom, int mapNo, boolean autoMapped) {
            int marker = ++tokens; originalMaps.put(marker, mapNo); super.setAtomMapNo(atom, marker, false);
        }
        void clearMap(int atom) { super.setAtomMapNo(atom, 0, false); }
    }
}
