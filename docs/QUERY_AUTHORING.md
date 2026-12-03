# Native OCL query authoring through MCP

Structurized provides four query tools: `create_query`, `inspect_query`, `edit_query`,
and `test_query`. The Java implementation is `OclQueryService` in
`structurized-ai-core`; it does not require a Prism session, a Hyperspace index,
or a graphical editor. MCP schemas enumerate supported constraint fields.

## An expressive scaffold query

Call `create_query` with:

```json
{
  "name": "Para-substituted amino aromatic core",
  "input": {"format": "smiles", "value": "Nc1ccccc1"},
  "atom_constraints": [
    {"input_atoms": [2, 6], "elements": {"mode": "include", "symbols": ["C", "N"]}},
    {"input_atoms": [4], "additional_substitution": "required"},
    {"input_atoms": [1, 2, 3, 5, 6], "additional_substitution": "forbidden"}
  ]
}
```

Input indices count **SMILES atom tokens**, starting at zero. They are not byte
offsets, ring-closure numbers, or canonical OCL indices. In this example the
exocyclic nitrogen is 0, its attached ring atom is 1, and the para ring atom is 4.
The core permits C/N alternatives at the two positions adjacent to atom 1,
requires an additional neighbour at the para position, and closes the other ring
positions. Substitution of the exocyclic nitrogen remains unrestricted.

The response contains `query_id`, `revision`, `atoms`, `bonds`, `warnings`,
`authoring`, and `portable_query`. Inspect the effective constraints before
searching. For example, `graph_ring` and `graph_aromatic` describe structural
restrictions in addition to the explicit `ring` and `aromaticity` predicates.
An empty `allowed_hydrogen_counts` means no explicit hydrogen-count predicate;
otherwise it lists permitted native states 0, 1, 2, and 3 (three or more), with
the exact native mask also available as `features_hex`. `allowed_ring_bond_counts`
similarly exposes native states 0, 2, 3, and 4 (four or more), independently of
drawn ring topology. Source radical state and abnormal valence are also reported.

## Test chemical intent

Copy the returned query ID and revision into `test_query`:

```json
{
  "query_id": "q1",
  "revision": 1,
  "include_atom_mappings": true,
  "examples": [
    {"label": "para substituent", "smiles": "Nc1ccc(C)cc1", "expected": true},
    {"label": "C/N alternatives", "smiles": "Nc1ncc(C)cn1", "expected": true},
    {"label": "missing substituent", "smiles": "Nc1ccccc1", "expected": false},
    {"label": "forbidden position", "smiles": "Nc1cc(C)ccc1", "expected": false}
  ]
}
```

Results include actual matches, expectation status, and optionally one native
query-to-target atom mapping. Target indices refer to the parsed OCL target
graph, not necessarily input SMILES order. Invalid examples have `matches: null`
and an error code, rather than masquerading as negative matches. The result is
tied to the query revision and its semantic digest. No failed-match explanation
is inferred without evidence.

## Addressing and immutable edits

Atom constraints select exactly one of:

- `input_atoms`: zero-based original SMILES/SMARTS atom-token positions;
- `atom_maps`: original positive atom-map labels, e.g. 17 from `[C:17]`;
- `atoms`: references returned by inspection, e.g. `q1/r1/a3`.

Canonicalization remaps these labels explicitly. Ordinary explicit hydrogen
atoms may be normalized into OCL hydrogen predicates and cease to be independently
addressable; selecting such an input position fails clearly. Duplicate atom-map
labels are rejected. Bracket hydrogens/valence metadata are preserved according
to the selected SMILES or SMARTS parsing mode; atom maps are labels, not a reason
to silently remove those chemical restrictions.

Call `inspect_query` with `query_id` and `revision` to recover an exact snapshot.
Call `edit_query` with `query_id`, `base_revision`, optional `name`, and the same
constraint arrays. References must belong to the latest revision. A successful
edit returns the next revision; failed edits publish nothing. Previous revisions
remain inspectable and testable. To branch an old revision, import its portable
document with `create_query`.

Each atom constraint may set:

| Field | Values |
| --- | --- |
| `elements.mode` | `include`, `exclude`, `any`, `original` |
| `elements.symbols` | 1–32 exact element symbols for include/exclude; absent for any/original |
| `additional_substitution` | `allowed`, `required`, `forbidden` |
| `ring` | `any`, `ring`, `chain` |
| `aromaticity` | `any`, `aromatic`, `nonaromatic` |
| `match_stereo` | Boolean; true requires a defined source configuration |

`original` restores the element identity/list from the initial imported graph,
without resetting unrelated features. Hydrogen element alternatives are deferred;
use supported SMARTS hydrogen predicates instead.

Bond constraints select exactly one of `bonds` (returned bond refs),
`input_atom_pairs`, `atom_map_pairs`, or `atom_pairs` (returned atom refs).
Endpoint pairs are unordered and must identify an existing graph bond.

| Field | Values |
| --- | --- |
| `types` | Nonempty alternatives from `single`, `double`, `triple`, `delocalized`, `metal_ligand`, `quadruple`, `quintuple`, or `any` |
| `ring` | `any`, `ring`, `chain` |
| `aromaticity` | `any`, `aromatic`, `nonaromatic` |
| `match_stereo` | Boolean; true requires a defined source configuration |

Delocalized bond representation and aromaticity predicates are separate OCL
concepts. `any` bond type still requires a connection. Rare bond types are native
OCL representations, not a guarantee that a particular Hyperspace library uses
them. `any` ring/aromaticity clears only the explicit predicate; it cannot erase
drawn topology. Contradictions and repeated assignments to the same feature in
one request are rejected instead of depending on edit order.

Additional substitution compares target neighbours with the query graph, rather
than specifying a substituent identity or a hydrogen count. Native atom/bond
stereo predicates are preserved; unchanged source stereo follows OCL defaults.
There is no salt, tautomer, or protonation normalization.

## Portable queries and restart behavior

`portable_query` is a versioned `structurized.ocl-query/v1` document containing
the native fragment IDCode, optional coordinates, OCL version, matching profile,
required-feature manifest, source revision, and SHA-256 semantic digest. The
digest covers schema, OCL version, profile, and IDCode; coordinates are depiction
metadata. Do not manufacture IDCodes or edit a portable document manually.

Query history is session-local. Retain the portable document to recover a query
after restart, using:

```json
{"input": {"format": "portable", "document": "<the complete portable_query object>"}}
```

The `document` value is an object, not the illustrative string above. Re-import
checks the schema/version/profile, digest, native feature allowlist, and required
features. A fresh query ID and fresh references are returned. Original source
atom labels are provenance in the authoring history; they are not assumed to be
encoded in an ordinary IDCode. Raw native query import uses `format: "idcode"`
and `value`; MOL input uses `format: "mol"`. Both use returned refs for editing.

SMARTS import explicitly enables unresolved-feature warnings and rejects them.
Warning-free parsing still has to pass the feature allowlist. Schema v1 supports
the table above plus native hydrogen-count and ring-bond-count predicates. Recursive SMARTS, bridge
bonds, disconnected queries, and additional degree/ring-size/charge-state query
bitfields are deferred; explicit atom charges and isotopes are preserved.

Limits: 16,384 input characters, 256 search atoms, 128 combined constraint groups,
and 1–50 test examples of up to 512 atoms each. Example matching uses first-match
mode, a two-second per-example limit and a ten-second matching budget per batch.
Timed-out examples are errors. The current Hyperspace workbench accepts only
64 query atoms; oversized generic queries report that backend limitation.

## Hyperspace handoff

Use Hyperspace MCP in `--workbench /path/to/connection.json` mode. The separate
preparation-only mode does not execute these searches.

1. Read `wb_workspace_state` and obtain the current workspace `revision`.
2. Call `wb_query_create` with `format: "idcode"`,
   `structure: portable_query.idcode`, `fragment: true`, optionally `coordinates`,
   and the current `expectedRevision`.
3. Use the **returned Hyperspace query ID** for `wb_query_inspect`/`wb_query_test`.
   Hyperspace example tests take an array of SMILES strings.
4. Refresh workspace revision, then call `wb_search_substructure` with `queryId`,
   loaded `assetIds`, explicit `threads`/`familyLimit`, and `expectedRevision`.
5. Monitor `wb_job_status`; inspect `wb_run_families`. Request concrete products
   with `wb_search_expand`, an explicit `maxProducts`, and the latest revision.

Copy IDCodes verbatim. Do not round-trip through SMILES/SMARTS or confuse query
revision numbers with Hyperspace workspace revisions. Match-mode compatibility
must be verified when changing the OCL version or engine profile. Keep the source
portable document with experiment provenance; the existing Hyperspace import
stores the native query but does not consume Structurized's metadata envelope.
Family counts can overlap and limits remain explicit; bounded expansion is not
an exhaustive enumeration of an enormous space.
Stereo matching predicates are relaxed only during Hyperspace synthon candidate
discovery: cutting through a stereocentre can change the intermediate parity
representation. Families may therefore contain both enantiomers. Every retained
assembled product is checked with the pinned original stereo query, and the run's
scope text records this relaxation. Direct query example tests use the original
native predicates throughout.

## Verification and executable cross-server contract

From the Structurized repository:

```sh
mvn -pl structurized-ai-mcp -am -Dgpg.skip=true test
```

`QueryMcpToolsTest` exercises actual MCP requests and writes 18 native query
fixtures to `structurized-ai-mcp/target/query-contract.json`. Core tests check
feature semantics, input correspondence, revisions, validation, and round trips.

From the sibling Hyperspace repository, with the appropriate absolute fixture path:

```sh
mvn -pl openchemlib-hyperspace-workbench -am -Dgpg.skip=true \
  -Dtest=BuildingBlockQueryCompletenessTest,SynthonAssemblyStereoTest,StructurizedQueryContractTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dstructurized.queryContract=/absolute/path/structurized/structurized-ai-mcp/target/query-contract.json \
  test
```

The opt-in cross-server test uses the real Hyperspace MCP workbench adapter and
loopback owner, checks identical example matches, and compares combinatorial
search results against all 32 tuples of a public synthetic 8-by-4 synthon reaction
and the isomers of separate 2-by-1 tetrahedral and geometric stereo reactions
(36 source tuples total).
It covers substitution at assembly joins, element alternatives/exclusions,
wildcards, ring/aromaticity predicates, bond alternatives, and stereo example
matching. Its report is written to
`openchemlib-hyperspace-workbench/target/structurized-query-contract-report.json`.
The core building-block regression runs without the external fixture property.

The Hyperspace building-block screener now retains all matching synthons across
fingerprint buckets. Previously it returned the first match in each set, which
made aggregated families incomplete for these generalized queries. Final native
matching after assembly remains necessary; it cannot recover hits lost in pruning.
The standard assembler also rigidly aligns incoming 2D synthons along their
connector vectors before joining them. This preserves E/Z geometry when replacing
a connector adjacent to a double bond, independently of whether the synthons came
from SMILES coordinates or an IDCode round trip. Direct geometric and tetrahedral
stereo regressions cover this assembly behavior without external fixtures.
