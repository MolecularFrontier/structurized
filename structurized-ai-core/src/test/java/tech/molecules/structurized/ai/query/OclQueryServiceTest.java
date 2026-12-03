package tech.molecules.structurized.ai.query;

import java.util.*;
import org.junit.jupiter.api.Test;
import tech.molecules.structurized.ai.model.ChemOperationException;
import tech.molecules.structurized.ai.query.QueryModels.*;
import static org.junit.jupiter.api.Assertions.*;

class OclQueryServiceTest {
    private final OclQueryService service = new OclQueryService();
    private AtomConstraint atom(List<Integer> indices, Elements e, String substitution, String ring, String aromatic, Boolean stereo) {
        return new AtomConstraint(indices, null, null, e, substitution, ring, aromatic, stereo);
    }
    private Inspection create(String smiles, AtomConstraint... constraints) {
        return service.create(new CreateRequest("test", new Input("smiles", smiles, null, null), List.of(constraints), null));
    }
    private List<Boolean> matches(Inspection q, String... smiles) {
        var result = service.test(q.queryId(), q.revision(), Arrays.stream(smiles).map(s -> new Example(s, s, null)).toList(), true);
        assertTrue(result.expectationsPassed(), result.toString());
        return result.examples().stream().map(ExampleResult::matches).toList();
    }
    private void error(String code, Runnable work) { assertEquals(code, assertThrows(ChemOperationException.class, work::run).code()); }

    @Test void expressiveParaScaffoldUsesActualInputPositionsAfterCanonicalization() {
        var q = create("Nc1ccccc1",
                atom(List.of(2, 6), new Elements("include", List.of("C", "N")), null, null, null, null),
                atom(List.of(4), null, "required", null, null, null),
                atom(List.of(1, 2, 3, 5, 6), null, "forbidden", null, null, null));
        assertEquals(List.of(true, true, false, false, false), matches(q,
                "Nc1ccc(C)cc1", "Nc1ncc(C)cn1", "Nc1ccccc1", "Nc1cc(C)ccc1", "Nc1ccc(C)c(C)c1"));
        assertEquals(7, q.atoms().size());
        assertEquals("required", q.atoms().stream().filter(a -> Objects.equals(4, a.inputIndex())).findFirst().orElseThrow().additionalSubstitution());
    }

    @Test void requiredAndForbiddenSubstitutionAndElementModesAreIndependent() {
        var q = create("CCO", atom(List.of(1), null, "required", null, null, null), atom(List.of(2), null, "forbidden", null, null, null));
        assertEquals(List.of(true, false, false), matches(q, "CC(O)C", "CCO", "CC(C)OC"));
        var any = create("C", atom(List.of(0), new Elements("any", null), null, null, null, null));
        assertEquals(List.of(true, true, true), matches(any, "C", "N", "O"));
        var excluded = create("C", atom(List.of(0), new Elements("exclude", List.of("N", "O")), null, null, null, null));
        assertEquals(List.of(true, false, false, true), matches(excluded, "C", "N", "O", "F"));
        var include = service.edit(new EditRequest(excluded.queryId(), 1, null,
                List.of(atom(List.of(0), new Elements("include", List.of("N")), null, null, null, null)), null));
        assertEquals(List.of(false, true, false), matches(include, "C", "N", "O"));
        var restored = service.edit(new EditRequest(include.queryId(), 2, null,
                List.of(atom(List.of(0), new Elements("original", null), null, null, null, null)), null));
        assertEquals(List.of(true, false), matches(restored, "C", "N"));
    }

    @Test void atomAndBondRingAromaticityAndBondAlternativesHavePositiveAndNegativeCases() {
        assertEquals(List.of(true, false), matches(create("C", atom(List.of(0), null, null, "ring", null, null)), "C1CCCCC1", "CCC"));
        assertEquals(List.of(false, true), matches(create("C", atom(List.of(0), null, null, "chain", null, null)), "C1CCCCC1", "CCC"));
        assertEquals(List.of(true, false), matches(create("C", atom(List.of(0), null, null, null, "aromatic", null)), "c1ccccc1", "CC"));
        assertEquals(List.of(false, true), matches(create("C", atom(List.of(0), null, null, null, "nonaromatic", null)), "c1ccccc1", "CC"));
        var q = service.create(new CreateRequest(null, new Input("smiles", "CC", null, null), null,
                List.of(new BondConstraint(null, List.of(List.of(1, 0)), null, null, List.of("single", "double"), null, null, null))));
        assertEquals(List.of(true, true, false), matches(q, "CC", "C=C", "C#C"));
        var triple = service.edit(new EditRequest(q.queryId(), 1, null, null,
                List.of(new BondConstraint(List.of(q.bonds().getFirst().ref()), null, null, null, List.of("triple"), null, null, null))));
        assertEquals(List.of(false, true), matches(triple, "CC", "C#C"));
        var any = service.edit(new EditRequest(q.queryId(), 2, null, null,
                List.of(new BondConstraint(null, List.of(List.of(0, 1)), null, null, List.of("any"), "ring", null, null))));
        assertEquals(List.of(true, false), matches(any, "C1CCCCC1", "CCC"));
        var aromaticBond = service.create(new CreateRequest(null, new Input("smiles", "CC", null, null), null,
                List.of(new BondConstraint(null, List.of(List.of(0, 1)), null, null, List.of("any"), null, "aromatic", null))));
        assertEquals(List.of(true, false), matches(aromaticBond, "c1ccccc1", "CC"));
    }

    @Test void explicitHydrogensBranchesAndMapLabelsRemainCorrectlyAddressable() {
        var q = create("[H][C:10]([O:20])C");
        Atom oxygen = q.atoms().stream().filter(a -> Objects.equals(20, a.atomMap())).findFirst().orElseThrow();
        assertEquals(2, oxygen.inputIndex());
        var edited = service.edit(new EditRequest(q.queryId(), 1, null,
                List.of(new AtomConstraint(null, List.of(20), null, null, "forbidden", null, null, null)), null));
        assertEquals("forbidden", edited.atoms().stream().filter(a -> Objects.equals(20, a.atomMap())).findFirst().orElseThrow().additionalSubstitution());
        var ring = create("C1C(C)CCC1");
        assertEquals(6, ring.atoms().size());
        assertEquals(Set.of(0,1,2,3,4,5), new HashSet<>(ring.atoms().stream().map(Atom::inputIndex).toList()));
        error("invalid_atom_reference", () -> create("[C:1][O:1]"));
    }

    @Test void editsAreAtomicStaleRefsFailAndOldRevisionsRemainReadable() {
        var first = create("CCO");
        String ref = first.atoms().getFirst().ref();
        var next = service.edit(new EditRequest(first.queryId(), 1, null,
                List.of(new AtomConstraint(null, null, List.of(ref), null, "required", null, null, null)), null));
        assertEquals(2, next.revision());
        assertEquals(first, service.inspect(first.queryId(), 1));
        error("stale_query_reference", () -> service.edit(new EditRequest(first.queryId(), 1, null, List.of(atom(List.of(0), null, "forbidden", null, null, null)), null)));
        error("stale_query_reference", () -> service.edit(new EditRequest(first.queryId(), 2, null, List.of(new AtomConstraint(null,null,List.of(ref),null,"allowed",null,null,null)), null)));
        error("conflicting_constraints", () -> service.edit(new EditRequest(first.queryId(), 2, null,
                List.of(atom(List.of(0), null, "required", null,null,null), atom(List.of(0),null,"forbidden",null,null,null)),null)));
        assertEquals(next, service.inspect(first.queryId(), 2));
    }

    @Test void strictSmartsRejectsWarningsUnsupportedFeaturesAndContradictions() {
        error("unresolved_smarts_feature", () -> service.create(new CreateRequest(null, new Input("smarts", "[C;!r8]",null,null),null,null)));
        error("unsupported_query_feature", () -> service.create(new CreateRequest(null, new Input("smarts", "[$(CC)]",null,null),null,null)));
        error("unsupported_query_feature", () -> create("C.C"));
        error("conflicting_constraints", () -> create("C1CCCCC1", atom(List.of(0),null,null,"chain",null,null)));
        error("conflicting_constraints", () -> create("c1ccccc1", atom(List.of(0),null,null,null,"nonaromatic",null)));
        var q = service.create(new CreateRequest(null,new Input("smarts","[C;H1]",null,null),null,null));
        assertEquals(List.of(true,false),matches(q,"CC(C)O","CCO"));
        assertEquals(List.of(1), q.atoms().getFirst().allowedHydrogenCounts());
    }

    @Test void stereoMatchingAndPortableRoundTripsPreserveNativeSemantics() {
        var q = create("F[C@](Cl)(Br)I",atom(List.of(1),null,null,null,null,true));
        assertEquals(List.of(true,false),matches(q,"F[C@](Cl)(Br)I","F[C@@](Cl)(Br)I"));
        var imported = new OclQueryService().create(new CreateRequest("import",new Input("portable",null,null,q.portableQuery()),null,null));
        assertEquals(q.portableQuery().idcode(), imported.portableQuery().idcode());
        assertEquals(q.portableQuery().semanticDigest(), imported.portableQuery().semanticDigest());
        assertTrue(imported.atoms().stream().allMatch(a -> a.inputIndex() == null));
        PortableQuery p = q.portableQuery();
        var forged = new PortableQuery(p.schema(),p.source(),p.oclVersion(),true,p.idcode(),p.coordinates(),p.matchingProfile(),p.requiredFeatures(),"bad");
        error("invalid_query_document", () -> service.create(new CreateRequest(null,new Input("portable",null,null,forged),null,null)));
    }

    @Test void exampleFailuresAreSeparateFromNegativeMatchesAndTiedToRevision() {
        var q=create("CO");
        var result=service.test(q.queryId(),1,List.of(new Example("positive","CCO",true),new Example("wrong expectation","CC",true),new Example("invalid","not smiles",false)),true);
        assertFalse(result.expectationsPassed());
        assertEquals(true,result.examples().get(0).matches());
        assertFalse(result.examples().get(0).atomMapping().isEmpty());
        assertEquals(false,result.examples().get(1).matches());
        assertNull(result.examples().get(2).matches());
        assertEquals("invalid_structure",result.examples().get(2).errorCode());
    }

    @Test void doubleBondStereoAndDepictionCoordinatesSurviveNativeEncoding() throws Exception {
        var q = service.create(new CreateRequest(null, new Input("smiles", "C/C=C/Cl", null, null), null,
                List.of(new BondConstraint(null, List.of(List.of(1, 2)), null, null, null, null, null, true))));
        assertEquals(List.of(true, false), matches(q, "C/C=C/Cl", "C/C=C\\Cl"));
        var m = new com.actelion.research.chem.StereoMolecule();
        new com.actelion.research.chem.SmilesParser().parse(m, "CCO");
        var canonizer = new com.actelion.research.chem.Canonizer(m);
        String idcode = canonizer.getIDCode();
        var withCoordinates = service.create(new CreateRequest(null, new Input("idcode", idcode, canonizer.getEncodedCoordinates(), null), null, null));
        var withoutCoordinates = service.create(new CreateRequest(null, new Input("idcode", idcode, null, null), null, null));
        assertFalse(withCoordinates.portableQuery().coordinates().isBlank());
        assertEquals(withCoordinates.portableQuery().semanticDigest(), withoutCoordinates.portableQuery().semanticDigest());
    }
}
