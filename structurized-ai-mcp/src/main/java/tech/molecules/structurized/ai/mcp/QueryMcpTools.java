package tech.molecules.structurized.ai.mcp;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import tech.molecules.structurized.ai.model.ChemOperationException;
import tech.molecules.structurized.ai.query.OclQueryService;
import tech.molecules.structurized.ai.query.QueryModels.*;

/** Thin, explicitly typed MCP adapter. Chemistry and revision storage live in ai-core. */
final class QueryMcpTools {
    private final OclQueryService service = new OclQueryService();
    private final ObjectMapper json = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();

    List<McpToolDefinition> definitions() {
        Map<String, Object> atom = atomConstraint(), bond = bondConstraint();
        return List.of(
                new McpToolDefinition("create_query", "Create an immutable native OCL fragment query from SMILES/SMARTS/IDCode/MOL or a portable document. Optional typed constraints use zero-based input atom order or atom-map labels. Returns effective predicates, revision refs and a lossless portable_query for Hyperspace.",
                        object(Map.of("name", text(), "input", input(), "atom_constraints", array(atom, 128), "bond_constraints", array(bond, 128)), "input")),
                new McpToolDefinition("inspect_query", "Inspect one exact query revision, including effective element/substitution/ring/aromaticity predicates, structural restrictions, addressable refs, supported-feature metadata, and portable_query. Old revisions remain readable.",
                        object(Map.of("query_id", text(), "revision", positive()), "query_id", "revision")),
                new McpToolDefinition("edit_query", "Atomically create the next immutable query revision. Use refs from the latest inspected revision, input atom indices, or original atom-map labels. Stale references and conflicting assignments fail without changing the previous query. 'any' clears an explicit predicate; it does not remove drawn ring/aromatic topology.",
                        object(Map.of("query_id", text(), "base_revision", positive(), "name", text(), "atom_constraints", array(atom, 128), "bond_constraints", array(bond, 128)), "query_id", "base_revision")),
                new McpToolDefinition("test_query", "Test an exact query revision against 1–50 concrete SMILES examples, optionally with expected booleans. Returns actual matches, expectation failures, per-example errors, and optionally one atom mapping per positive example. Uses native OCL default matching; no inferred failure explanations.",
                        object(Map.of("query_id", text(), "revision", positive(), "include_atom_mappings", Map.of("type", "boolean"),
                                "examples", array(object(Map.of("label", text(), "smiles", text(), "expected", Map.of("type", "boolean")), "smiles"), 50)), "query_id", "revision", "examples")));
    }

    Object call(String name, ObjectNode args) {
        try {
            if (name.equals("create_query")) {
                required(args, "input");
                if (!args.path("input").isObject()) throw new ChemOperationException("invalid_arguments", "input must be an object");
                required((ObjectNode) args.get("input"), "format");
            } else {
                required(args, "query_id"); required(args, name.equals("edit_query") ? "base_revision" : "revision");
            }
            Object result = switch (name) {
                case "create_query" -> service.create(json.treeToValue(args, CreateRequest.class));
                case "edit_query" -> service.edit(json.treeToValue(args, EditRequest.class));
                case "inspect_query" -> {
                    Reference r = json.treeToValue(args, Reference.class); yield service.inspect(r.queryId(), r.revision());
                }
                case "test_query" -> {
                    TestRequest r = json.treeToValue(args, TestRequest.class); yield service.test(r.queryId(), r.revision(), r.examples(), Boolean.TRUE.equals(r.includeAtomMappings()));
                }
                default -> throw new ChemOperationException("tool_not_found", "Unknown query tool: " + name);
            };
            return json.valueToTree(result);
        } catch (ChemOperationException e) { throw e; }
        catch (Exception e) { throw new ChemOperationException("invalid_arguments", "Query request: " + e.getMessage(), e); }
    }

    private static void required(ObjectNode args, String field) {
        if (!args.hasNonNull(field)) throw new ChemOperationException("invalid_arguments", "Required query field: " + field);
    }
    private record Reference(String queryId, long revision) {}
    private record TestRequest(String queryId, long revision, List<Example> examples, Boolean includeAtomMappings) {}

    private static Map<String, Object> input() {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("format", enumeration("smiles", "smarts", "idcode", "mol", "portable"));
        properties.put("value", text()); properties.put("coordinates", text());
        properties.put("document", portable());
        var schema = object(properties, "format");
        schema.put("oneOf", List.of(Map.of("required", List.of("value"), "properties", Map.of("format", enumeration("smiles", "smarts", "idcode", "mol"))),
                Map.of("required", List.of("document"), "properties", Map.of("format", enumeration("portable")))));
        return schema;
    }
    private static Map<String, Object> portable() {
        return object(Map.of("schema", text(), "source", object(Map.of("query_id", text(), "revision", positive()), "query_id", "revision"),
                "ocl_version", text(), "fragment", Map.of("type", "boolean"), "idcode", text(), "coordinates", text(),
                "matching_profile", text(), "required_features", Map.of("type", "array", "items", text(), "maxItems", 32), "semantic_digest", text()),
                "schema", "ocl_version", "fragment", "idcode", "matching_profile", "required_features", "semantic_digest");
    }
    private static Map<String, Object> atomConstraint() {
        var props = new LinkedHashMap<String, Object>();
        props.put("input_atoms", array(nonnegative(), 256)); props.put("atom_maps", array(positive(), 256)); props.put("atoms", array(text(), 256));
        var elements = object(Map.of("mode", enumeration("original", "any", "include", "exclude"), "symbols", array(text(), 32)), "mode");
        props.put("elements", elements); props.put("additional_substitution", enumeration("allowed", "forbidden", "required"));
        props.put("ring", enumeration("any", "ring", "chain")); props.put("aromaticity", enumeration("any", "aromatic", "nonaromatic"));
        props.put("match_stereo", Map.of("type", "boolean"));
        var schema = object(props);
        schema.put("oneOf", List.of(Map.of("required", List.of("input_atoms")), Map.of("required", List.of("atom_maps")), Map.of("required", List.of("atoms"))));
        return schema;
    }
    private static Map<String, Object> bondConstraint() {
        var props = new LinkedHashMap<String, Object>();
        props.put("bonds", array(text(), 512)); props.put("input_atom_pairs", array(pair(nonnegative()), 512));
        props.put("atom_map_pairs", array(pair(positive()), 512)); props.put("atom_pairs", array(pair(text()), 512));
        props.put("types", array(enumeration("single", "double", "triple", "delocalized", "metal_ligand", "quadruple", "quintuple", "any"), 8));
        props.put("ring", enumeration("any", "ring", "chain")); props.put("aromaticity", enumeration("any", "aromatic", "nonaromatic")); props.put("match_stereo", Map.of("type", "boolean"));
        var schema = object(props);
        schema.put("oneOf", List.of(Map.of("required", List.of("bonds")), Map.of("required", List.of("input_atom_pairs")), Map.of("required", List.of("atom_map_pairs")), Map.of("required", List.of("atom_pairs"))));
        return schema;
    }
    private static Map<String, Object> object(Map<String, ?> properties, String... required) {
        var result = new LinkedHashMap<String, Object>(); result.put("type", "object"); result.put("properties", properties);
        result.put("additionalProperties", false); if (required.length > 0) result.put("required", List.of(required)); return result;
    }
    private static Map<String, Object> array(Map<String, Object> items, int max) { return Map.of("type", "array", "items", items, "minItems", 1, "maxItems", max); }
    private static Map<String, Object> pair(Map<String, Object> items) { return Map.of("type", "array", "items", items, "minItems", 2, "maxItems", 2); }
    private static Map<String, Object> text() { return Map.of("type", "string", "maxLength", 16_384); }
    private static Map<String, Object> positive() { return Map.of("type", "integer", "minimum", 1); }
    private static Map<String, Object> nonnegative() { return Map.of("type", "integer", "minimum", 0); }
    private static Map<String, Object> enumeration(String... values) { return Map.of("type", "string", "enum", List.of(values)); }
}
