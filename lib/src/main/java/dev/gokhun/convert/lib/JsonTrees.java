package dev.gokhun.convert.lib;

import static com.fasterxml.jackson.core.JsonParser.NumberTypeFP.BIG_DECIMAL;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.util.Collection;
import java.util.Date;
import java.util.Map;

/**
 * Reads and writes {@link JsonNode} trees directly on top of jackson-core's streaming API.
 *
 * <p>Going through {@code ObjectMapper} (readTree, writeValue, valueToTree, convertValue) makes
 * GraalVM's static analysis pull in all of jackson-databind's reflection-based bean
 * (de)serialization machinery, plus java.beans, java.sql, java.xml and their metadata. Trees only
 * need a handful of streaming calls, so doing it here keeps the native image much smaller. The node
 * types produced mirror what jackson-databind's default {@code JsonNodeDeserializer} and
 * {@code valueToTree} would create.
 */
final class JsonTrees {
  private static final JsonNodeFactory FACTORY = JsonNodeFactory.instance;
  private static final JsonFactory JSON_FACTORY = new JsonFactory();

  private JsonTrees() {}

  /** Same semantics as {@code ObjectMapper.readTree}: empty input yields a missing node. */
  static JsonNode read(JsonParser parser) throws IOException {
    try (parser) {
      var token = parser.currentToken();
      if (token == null) {
        token = parser.nextToken();
      }
      return token == null ? MissingNode.getInstance() : readValue(parser, token);
    }
  }

  /** Reads the value starting at {@code token}, leaving the parser on its last token. */
  static JsonNode readValue(JsonParser parser, JsonToken token) throws IOException {
    return switch (token) {
      case START_OBJECT -> readObject(parser);
      case START_ARRAY -> readArray(parser);
      case VALUE_STRING -> FACTORY.textNode(parser.getText());
      case VALUE_NUMBER_INT ->
        switch (parser.getNumberType()) {
          case INT -> FACTORY.numberNode(parser.getIntValue());
          case LONG -> FACTORY.numberNode(parser.getLongValue());
          default -> FACTORY.numberNode(parser.getBigIntegerValue());
        };
      case VALUE_NUMBER_FLOAT ->
        parser.getNumberTypeFP() == BIG_DECIMAL
            ? FACTORY.numberNode(parser.getDecimalValue().stripTrailingZeros())
            : FACTORY.numberNode(parser.getDoubleValue());
      case VALUE_TRUE -> FACTORY.booleanNode(true);
      case VALUE_FALSE -> FACTORY.booleanNode(false);
      case VALUE_NULL -> FACTORY.nullNode();
      case VALUE_EMBEDDED_OBJECT -> fromObject(parser.getEmbeddedObject());
      default -> throw new IOException("Unexpected token: " + token);
    };
  }

  private static ObjectNode readObject(JsonParser parser) throws IOException {
    var node = FACTORY.objectNode();
    var token = parser.nextToken();
    for (; token == JsonToken.FIELD_NAME; token = parser.nextToken()) {
      var name = parser.currentName();
      node.replace(name, readValue(parser, nextToken(parser)));
    }
    if (token != JsonToken.END_OBJECT) {
      throw new IOException("Unexpected token in object: " + token);
    }
    return node;
  }

  private static ArrayNode readArray(JsonParser parser) throws IOException {
    var node = FACTORY.arrayNode();
    for (var token = nextToken(parser); token != JsonToken.END_ARRAY; token = nextToken(parser)) {
      node.add(readValue(parser, token));
    }
    return node;
  }

  private static JsonToken nextToken(JsonParser parser) throws IOException {
    var token = parser.nextToken();
    if (token == null) {
      throw new IOException("Unexpected end of input");
    }
    return token;
  }

  /**
   * Converts plain Java values (as produced by SnakeYAML's {@code SafeConstructor}) into a tree,
   * mirroring {@code ObjectMapper.valueToTree} defaults (dates become epoch millis). SnakeYAML
   * yields {@code java.util.Date} for {@code !!timestamp} values, hence the suppression.
   */
  @SuppressWarnings("JavaUtilDate")
  static JsonNode fromObject(Object value) throws IOException {
    return switch (value) {
      case null -> FACTORY.nullNode();
      case JsonNode node -> node;
      case String text -> FACTORY.textNode(text);
      case Boolean bool -> FACTORY.booleanNode(bool);
      case Integer number -> FACTORY.numberNode(number);
      case Long number -> FACTORY.numberNode(number);
      case BigInteger number -> FACTORY.numberNode(number);
      case Double number -> FACTORY.numberNode(number);
      case Float number -> FACTORY.numberNode(number);
      case Date date -> FACTORY.numberNode(date.getTime());
      case byte[] bytes -> FACTORY.binaryNode(bytes);
      case Map<?, ?> map -> {
        var node = FACTORY.objectNode();
        for (var entry : map.entrySet()) {
          if (entry.getKey() == null) {
            throw new IOException("Null key for a Map not allowed in JSON");
          }
          node.replace(entry.getKey().toString(), fromObject(entry.getValue()));
        }
        yield node;
      }
      case Collection<?> collection -> {
        var node = FACTORY.arrayNode(collection.size());
        for (var element : collection) {
          node.add(fromObject(element));
        }
        yield node;
      }
      default -> FACTORY.textNode(value.toString());
    };
  }

  /** Renders a tree as compact JSON, like {@code JsonNode.toString()}. */
  static String toJson(JsonNode node) {
    var writer = new StringWriter();
    try {
      write(JSON_FACTORY.createGenerator(writer), node);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return writer.toString();
  }

  /** Writes a tree with the same generator calls jackson-databind's node serializers make. */
  static void write(JsonGenerator generator, JsonNode node) throws IOException {
    try (generator) {
      writeValue(generator, node);
    }
  }

  private static void writeValue(JsonGenerator generator, JsonNode node) throws IOException {
    switch (node.getNodeType()) {
      case OBJECT -> {
        generator.writeStartObject(node, node.size());
        for (var entry : node.properties()) {
          generator.writeFieldName(entry.getKey());
          writeValue(generator, entry.getValue());
        }
        generator.writeEndObject();
      }
      case ARRAY -> {
        generator.writeStartArray(node, node.size());
        for (var element : node) {
          writeValue(generator, element);
        }
        generator.writeEndArray();
      }
      case STRING -> generator.writeString(node.textValue());
      case NUMBER -> {
        switch (node.numberType()) {
          case INT -> generator.writeNumber(node.intValue());
          case LONG -> generator.writeNumber(node.longValue());
          case BIG_INTEGER -> generator.writeNumber(node.bigIntegerValue());
          case FLOAT -> generator.writeNumber(node.floatValue());
          case DOUBLE -> generator.writeNumber(node.doubleValue());
          case BIG_DECIMAL -> generator.writeNumber(node.decimalValue());
        }
      }
      case BOOLEAN -> generator.writeBoolean(node.booleanValue());
      // MissingNode serializes as an explicit null, same as jackson-databind.
      case NULL, MISSING -> generator.writeNull();
      case BINARY -> generator.writeBinary(node.binaryValue());
      case POJO -> throw new IOException("Unsupported node type: " + node.getNodeType());
    }
  }
}
