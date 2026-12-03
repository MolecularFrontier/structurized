package tech.molecules.structurized.ai.mcp;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QueryMcpToolsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final McpJsonRpcHandler server = McpJsonRpcHandler.createDefault();

    private JsonNode call(String tool, Object args) throws Exception {
        var request = Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/call", "params", Map.of("name", tool, "arguments", args));
        JsonNode response = json.readTree(server.handleJson(json.writeValueAsString(request)));
        assertFalse(response.has("error"), response.toString());
        return response.get("result");
    }
    private JsonNode ok(String tool, Object args) throws Exception {
        JsonNode result = call(tool, args); assertFalse(result.path("isError").asBoolean(), result.toString()); return result.path("structuredContent");
    }
    private Map<String, Object> input(String smiles) { return Map.of("input", Map.of("format", "smiles", "value", smiles)); }

    @Test void actualProtocolSupportsCreateInspectEditTestAndPortableReimport() throws Exception {
        JsonNode first = ok("create_query", input("CCO")); String id = first.path("query_id").asText();
        String oxygen = "";
        for (JsonNode atom : first.path("atoms")) if (atom.path("input_index").asInt() == 2) oxygen = atom.path("ref").asText();
        JsonNode next = ok("edit_query", Map.of("query_id", id, "base_revision", 1,
                "atom_constraints", List.of(Map.of("atoms", List.of(oxygen), "additional_substitution", "forbidden"))));
        assertEquals(2, next.path("revision").asInt());
        assertEquals(first, ok("inspect_query", Map.of("query_id", id, "revision", 1)));
        JsonNode test = ok("test_query", Map.of("query_id", id, "revision", 2, "include_atom_mappings", true,
                "examples", List.of(Map.of("smiles", "CCO", "expected", true), Map.of("smiles", "CCOC", "expected", false))));
        assertTrue(test.path("expectations_passed").asBoolean());
        assertEquals(3, test.path("examples").get(0).path("atom_mapping").size());
        JsonNode imported = ok("create_query", Map.of("input", Map.of("format", "portable", "document", next.path("portable_query"))));
        assertEquals(next.at("/portable_query/idcode"), imported.at("/portable_query/idcode"));
        assertNotEquals(id, imported.path("query_id").asText());
        assertEquals("stale_query_reference", call("edit_query", Map.of("query_id", id, "base_revision", 2,
                "atom_constraints", List.of(Map.of("atoms", List.of(oxygen), "additional_substitution", "required")))).at("/structuredContent/code").asText());
    }

    @Test void schemasAndRuntimeRejectTyposCoercionsAndUnsupportedSmarts() throws Exception {
        JsonNode listed = json.readTree(server.handleJson("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"));
        JsonNode create = null;
        for (JsonNode tool : listed.at("/result/tools")) if (tool.path("name").asText().equals("create_query")) create = tool;
        assertNotNull(create);
        assertTrue(create.at("/inputSchema/properties/atom_constraints/items/properties/additional_substitution/enum").toString().contains("required"));
        assertFalse(create.at("/inputSchema/properties/input/additionalProperties").asBoolean(true));
        assertEquals("invalid_arguments", call("create_query", Map.of("input", Map.of("format", "smiles", "value", "CC", "typo", true))).at("/structuredContent/code").asText());
        assertEquals("invalid_arguments", call("create_query", Map.of("input", Map.of("value", "CC"))).at("/structuredContent/code").asText());
        assertEquals("invalid_arguments", call("create_query", Map.of("input", Map.of("format", "smiles", "value", "CC", "coordinates", "ignored"))).at("/structuredContent/code").asText());
        assertEquals("invalid_arguments", call("create_query", Map.of("input", Map.of("format", "smiles", "value", "CC"),
                "atom_constraints", List.of(Map.of("input_atoms", List.of(0.8), "additional_substitution", "required")))).at("/structuredContent/code").asText());
        assertEquals("unresolved_smarts_feature", call("create_query", Map.of("input", Map.of("format", "smarts", "value", "[C;!r8]"))).at("/structuredContent/code").asText());
        JsonNode invalidExample = ok("create_query", input("CO"));
        JsonNode tested = ok("test_query", Map.of("query_id", invalidExample.path("query_id").asText(), "revision", 1,
                "examples", List.of(Map.of("smiles", "invalid smiles", "expected", false))));
        assertFalse(tested.path("expectations_passed").asBoolean());
        assertTrue(tested.path("examples").get(0).path("matches").isNull());
    }

    /** Produced via the real MCP protocol, consumed by the Hyperspace cross-server acceptance test. */
    @Test void exportsNativeQueryContractForHyperspaceDifferentialTests() throws Exception {
        ArrayNode fixtures = json.createArrayNode();
        addFixture(fixtures, "expressive_scaffold", "Nc1ccccc1", List.of(
                Map.of("input_atoms",List.of(2,6),"elements",Map.of("mode","include","symbols",List.of("C","N"))),
                Map.of("input_atoms",List.of(4),"additional_substitution","required"),
                Map.of("input_atoms",List.of(1,2,3,5,6),"additional_substitution","forbidden")), null);
        addFixture(fixtures,"required_join_substitution","CCCO",List.of(Map.of("input_atoms",List.of(1),"additional_substitution","required")),null);
        addFixture(fixtures,"forbidden_join_substitution","CCCO",List.of(Map.of("input_atoms",List.of(1,2),"additional_substitution","forbidden")),null);
        addFixture(fixtures,"any_atom","CCO",List.of(Map.of("input_atoms",List.of(1),"elements",Map.of("mode","any"))),null);
        addFixture(fixtures,"element_alternatives","CC",List.of(Map.of("input_atoms",List.of(0),"elements",Map.of("mode","include","symbols",List.of("C","N")))),null);
        addFixture(fixtures,"excluded_elements","CC",List.of(Map.of("input_atoms",List.of(0),"elements",Map.of("mode","exclude","symbols",List.of("N","O")))),null);
        for(String ring:List.of("ring","chain")) addFixture(fixtures,"atom_"+ring,"C",List.of(Map.of("input_atoms",List.of(0),"ring",ring)),null);
        for(String aromatic:List.of("aromatic","nonaromatic")) addFixture(fixtures,"atom_"+aromatic,"C",List.of(Map.of("input_atoms",List.of(0),"aromaticity",aromatic)),null);
        addFixture(fixtures,"bond_alternatives","CC",null,List.of(Map.of("input_atom_pairs",List.of(List.of(0,1)),"types",List.of("single","double"))));
        addFixture(fixtures,"any_bond","CC",null,List.of(Map.of("input_atom_pairs",List.of(List.of(0,1)),"types",List.of("any"))));
        for(String ring:List.of("ring","chain")) addFixture(fixtures,"bond_"+ring,"CC",null,List.of(Map.of("input_atom_pairs",List.of(List.of(0,1)),"types",List.of("any"),"ring",ring)));
        for(String aromatic:List.of("aromatic","nonaromatic")) addFixture(fixtures,"bond_"+aromatic,"CC",null,List.of(Map.of("input_atom_pairs",List.of(List.of(0,1)),"types",List.of("any"),"aromaticity",aromatic)));
        addFixture(fixtures,"stereo","F[C@](Cl)(Br)I",List.of(Map.of("input_atoms",List.of(1),"match_stereo",true)),null);
        addFixture(fixtures,"bond_stereo","C/C=C/Cl",null,List.of(Map.of("input_atom_pairs",List.of(List.of(1,2)),"match_stereo",true)));
        Files.createDirectories(Path.of("target"));
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/query-contract.json").toFile(),Map.of("schema","structurized-query-contract/v1","queries",fixtures));
        assertEquals(18,fixtures.size());
    }

    private void addFixture(ArrayNode fixtures,String name,String smiles,List<?> atoms,List<?> bonds) throws Exception {
        Map<String,Object> request=new LinkedHashMap<>(input(smiles));request.put("name",name);
        if(atoms!=null)request.put("atom_constraints",atoms);if(bonds!=null)request.put("bond_constraints",bonds);
        JsonNode q=ok("create_query",request);
        List<String> examples=List.of("CCO","CC(O)C","CCOC","CCCCO","CC(C)CO","c1ccccc1","C1CCCCC1","Nc1ccc(C)cc1","Nc1ncc(C)cn1","F[C@](Cl)(Br)I","F[C@@](Cl)(Br)I","C/C=C/Cl","C/C=C\\Cl");
        JsonNode tested=ok("test_query",Map.of("query_id",q.path("query_id").asText(),"revision",1,"examples",examples.stream().map(s->Map.of("smiles",s)).toList()));
        assertTrue(tested.path("expectations_passed").asBoolean(),tested.toString());
        fixtures.add(json.valueToTree(Map.of("name",name,"portable_query",q.path("portable_query"),"examples",tested.path("examples"))));
    }
}
