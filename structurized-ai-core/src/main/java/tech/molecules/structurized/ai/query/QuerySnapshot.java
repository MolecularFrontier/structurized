package tech.molecules.structurized.ai.query;

import java.util.List;
import tech.molecules.structurized.ai.query.QueryModels.*;

/** Only immutable encodings and copied collections are retained; never a shared mutable OCL molecule. */
record QuerySnapshot(String id, long revision, String name, Source parent, String idcode,
                     String coordinates, List<Origin> origins, Authoring authoring) {
    QuerySnapshot { origins = List.copyOf(origins); }
    record Origin(Integer inputIndex, Integer atomMap, Elements originalElements) {}
}
