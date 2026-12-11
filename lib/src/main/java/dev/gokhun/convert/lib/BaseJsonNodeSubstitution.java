package dev.gokhun.convert.lib;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BaseJsonNode;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;

/**
 * Native-image only: replaces {@code BaseJsonNode.toString()}, which delegates to a static
 * {@code JsonMapper} ({@code InternalNodeMapper}). Since {@code ObjectNode} keeps its children in a
 * {@code LinkedHashMap}, any reachable {@code Map.toString()} makes that method reachable, and with
 * it all of jackson-databind's reflective (de)serializers, java.xml and java.sql support. Rendering
 * the tree with {@link JsonTrees} produces the same compact JSON without any of that. The JVM
 * ignores this class.
 */
@TargetClass(BaseJsonNode.class)
final class BaseJsonNodeSubstitution {
  private BaseJsonNodeSubstitution() {}

  @Override
  @Substitute
  public String toString() {
    return JsonTrees.toJson((JsonNode) (Object) this);
  }
}
