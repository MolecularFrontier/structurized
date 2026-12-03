package tech.molecules.structurized.ai.query;

import com.actelion.research.chem.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import tech.molecules.structurized.ai.query.QueryModels.*;
import static tech.molecules.structurized.ai.query.QueryFeatureCompiler.*;

final class OclQueryInspector {
    static final String SCHEMA = "structurized.ocl-query/v1";
    static final String PROFILE = "ocl_sss_default_v1";
    static final String OCL_VERSION = oclVersion();
    private static final List<String> TYPES = List.of("single", "double", "triple", "delocalized", "metal_ligand", "quadruple", "quintuple");

    Inspection inspect(QuerySnapshot snapshot) {
        StereoMolecule m = new QueryFeatureCompiler().decode(snapshot).molecule();
        List<Atom> atoms = new ArrayList<>(); List<Bond> bonds = new ArrayList<>();
        Set<String> features = new TreeSet<>();
        for (int a = 0; a < m.getAtoms(); a++) {
            long f = m.getAtomQueryFeatures(a);
            var origin = snapshot.origins().get(a);
            Elements elements = elements(m, a);
            if (!elements.mode().equals("include") || elements.symbols().size() > 1) features.add("atom_elements");
            String substitution = (f & Molecule.cAtomQFNoMoreNeighbours) != 0 ? "forbidden" : (f & Molecule.cAtomQFMoreNeighbours) != 0 ? "required" : "allowed";
            if (!substitution.equals("allowed")) features.add("additional_substitution");
            if ((f & Molecule.cAtomQFRingState) != 0) features.add("atom_ring");
            if ((f & Molecule.cAtomQFAromState) != 0) features.add("atom_aromaticity");
            if (m.isAromaticAtom(a)) features.add("aromatic_graph");
            if ((f & Molecule.cAtomQFMatchStereo) != 0) features.add("atom_stereo");
            if ((f & Molecule.cAtomQFHydrogen) != 0) features.add("hydrogen_count");
            List<Integer> hydrogen = new ArrayList<>();
            for (int h = 0; h < 4; h++) if ((f & (Molecule.cAtomQFNot0Hydrogen << h)) == 0) hydrogen.add(h);
            List<Integer> ringCounts = new ArrayList<>();
            for (int category = 0; category < 4; category++) if ((f & (Molecule.cAtomQFNotChain << category)) == 0)
                ringCounts.add(category == 0 ? 0 : category + 1);
            atoms.add(new Atom(atomRef(snapshot, a), a, origin.inputIndex(), origin.atomMap(), elements,
                    m.getAtomCharge(a), m.getAtomMass(a), m.getAtomRadical(a), m.getAtomAbnormalValence(a),
                    substitution, m.getConnAtoms(a), atomRing(f), m.isRingAtom(a),
                    (f & Molecule.cAtomQFRingState) == 0 ? List.of() : List.copyOf(ringCounts),
                    atomArom(f), m.isAromaticAtom(a), (f & Molecule.cAtomQFMatchStereo) != 0,
                    (f & Molecule.cAtomQFHydrogen) == 0 ? List.of() : List.copyOf(hydrogen), Long.toHexString(f)));
        }
        for (int b = 0; b < m.getBonds(); b++) {
            int f = m.getBondQueryFeatures(b);
            List<String> types = allowedTypes(m, b);
            if ((f & Molecule.cBondQFAllBondTypes) != 0) features.add("bond_types");
            if ((f & Molecule.cBondQFRingState) != 0) features.add("bond_ring");
            if ((f & Molecule.cBondQFAromState) != 0) features.add("bond_aromaticity");
            if ((f & Molecule.cBondQFMatchStereo) != 0) features.add("bond_stereo");
            bonds.add(new Bond(bondRef(snapshot, b), b, atomRef(snapshot, m.getBondAtom(0, b)), atomRef(snapshot, m.getBondAtom(1, b)),
                    typeName(m.getBondType(b) & Molecule.cBondTypeMaskSimple), types,
                    (f & Molecule.cBondQFRing) != 0 ? "ring" : (f & Molecule.cBondQFNotRing) != 0 ? "chain" : "any", m.isRingBond(b),
                    (f & Molecule.cBondQFAromatic) != 0 ? "aromatic" : (f & Molecule.cBondQFNotAromatic) != 0 ? "nonaromatic" : "any",
                    m.isAromaticBond(b), (f & Molecule.cBondQFMatchStereo) != 0, Integer.toHexString(f)));
        }
        List<String> warnings = new ArrayList<>();
        warnings.add("Ring/aromatic graph flags are structural restrictions in addition to explicit predicates. 'any' clears only the explicit predicate.");
        warnings.add("Additional substitution counts neighbours relative to the query graph, independently of hydrogen-count constraints.");
        if (m.getAtoms() > 64) warnings.add("Current Hyperspace workbench accepts at most 64 query atoms; this query exceeds that backend limit.");
        if (atoms.stream().anyMatch(a -> a.allowedHydrogenCounts().size() > 0)) warnings.add("Native hydrogen-count states are preserved: 3 denotes three or more. Ring-bond-count state 4 denotes four or more.");
        if (atoms.stream().allMatch(a -> a.elements().mode().equals("any"))) warnings.add("All element identities are unrestricted; searching may produce very many candidates.");
        PortableQuery portable = new PortableQuery(SCHEMA, new Source(snapshot.id(), snapshot.revision()), OCL_VERSION, true,
                snapshot.idcode(), snapshot.coordinates(), PROFILE, List.copyOf(features), digest(snapshot.idcode()));
        return new Inspection(snapshot.id(), snapshot.revision(), snapshot.name(), snapshot.parent(), portable,
                List.copyOf(atoms), List.copyOf(bonds), List.copyOf(warnings), snapshot.authoring());
    }

    static void validatePortable(PortableQuery p) {
        require(p != null && SCHEMA.equals(p.schema()), "invalid_query_document", "Unsupported or missing portable query schema");
        require(OCL_VERSION.equals(p.oclVersion()) && PROFILE.equals(p.matchingProfile()), "incompatible_query_document", "OCL version and matching profile must match this server");
        require(p.fragment(), "invalid_query_document", "Portable query must be a fragment");
        require(p.idcode() != null && !p.idcode().isBlank() && p.idcode().length() <= MAX_TEXT, "invalid_query_document", "Portable query IDCode is missing or too large");
        require(digest(p.idcode()).equals(p.semanticDigest()), "invalid_query_document", "Portable query semantic_digest does not match IDCode/version/profile");
    }

    static String atomRef(QuerySnapshot s, int a) { return s.id() + "/r" + s.revision() + "/a" + a; }
    private static String bondRef(QuerySnapshot s, int b) { return s.id() + "/r" + s.revision() + "/b" + b; }
    private static String atomRing(long f) {
        long state = f & Molecule.cAtomQFRingState;
        if ((state & Molecule.cAtomQFNotChain) != 0) return "ring";
        return state == (Molecule.cAtomQFNot2RingBonds | Molecule.cAtomQFNot3RingBonds | Molecule.cAtomQFNot4RingBonds) ? "chain" : state == 0 ? "any" : "restricted_ring_bond_counts";
    }
    private static String atomArom(long f) { return (f & Molecule.cAtomQFAromatic) != 0 ? "aromatic" : (f & Molecule.cAtomQFNotAromatic) != 0 ? "nonaromatic" : "any"; }
    private static List<String> allowedTypes(StereoMolecule m, int b) {
        int mask = m.getBondQueryFeatures(b) & Molecule.cBondQFAllBondTypes;
        if (mask == 0) return List.of(typeName(m.getBondType(b) & Molecule.cBondTypeMaskSimple));
        int finalMask = mask;
        return TYPES.stream().filter(t -> (finalMask & bondType(t)) != 0).toList();
    }
    private static String typeName(int type) { return TYPES.stream().filter(t -> bondType(t) == type).findFirst().orElse("unknown"); }
    private static String digest(String idcode) {
        try {
            byte[] bytes = (SCHEMA + "\n" + OCL_VERSION + "\n" + PROFILE + "\n" + idcode).getBytes(StandardCharsets.UTF_8);
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static String oclVersion() {
        try (var in = Molecule.class.getResourceAsStream("/META-INF/maven/com.actelion.research/openchemlib/pom.properties")) {
            if (in != null) { Properties p = new Properties(); p.load(in); return p.getProperty("version"); }
        } catch (Exception e) { throw new IllegalStateException("Cannot identify OCL version", e); }
        String version = Molecule.class.getPackage().getImplementationVersion();
        if (version != null) return version;
        throw new IllegalStateException("OCL version metadata is required for portable queries");
    }
}
