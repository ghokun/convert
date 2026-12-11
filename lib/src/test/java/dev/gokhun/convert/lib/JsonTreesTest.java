package dev.gokhun.convert.lib;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** JsonTrees replaces ObjectMapper calls, so it must produce exactly what ObjectMapper would. */
final class JsonTreesTest {
  private static final JsonMapper MAPPER = new JsonMapper();
  private static final JsonFactory FACTORY = new JsonFactory();

  @DisplayName("Should read the same tree as ObjectMapper.readTree")
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "null",
        "42",
        "\"text\"",
        "[]",
        "{}",
        "[1, 2147483648, 12345678901234567890123, 2.5, -0.0, 1e400, true, false, null]",
        "{\"a\": 1, \"a\": 2, \"b\": {\"c\": [{\"d\": \"ğ ✓\"}, []]}}"
      })
  void read1(String json) throws IOException {
    assertThat(JsonTrees.read(FACTORY.createParser(json))).isEqualTo(MAPPER.readTree(json));
  }

  @DisplayName("Should write the same output as ObjectMapper, compact and pretty")
  @ParameterizedTest
  @ValueSource(
      strings = {
        "null",
        "[1, 2147483648, 12345678901234567890123, 2.5, -0.0, true, null, \"x\"]",
        "{\"a\": {\"b\": [{\"c\": 1}, [], {}]}, \"d\": \"ğ ✓\"}"
      })
  void write1(String json) throws IOException {
    var node = MAPPER.readTree(json);
    assertThat(JsonTrees.toJson(node)).isEqualTo(MAPPER.writeValueAsString(node));

    var pretty = new StringWriter();
    var generator = FACTORY.createGenerator(pretty);
    generator.setPrettyPrinter(new DefaultPrettyPrinter());
    JsonTrees.write(generator, node);
    assertThat(pretty.toString())
        .isEqualTo(MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(node));
  }

  @DisplayName("Should convert SnakeYAML values like ObjectMapper.valueToTree")
  @SuppressWarnings("JavaUtilDate")
  @Test
  void fromObject1() throws IOException {
    var map = new LinkedHashMap<Object, Object>();
    map.put("string", "text");
    map.put("int", 1);
    map.put("long", 2_147_483_648L);
    map.put("bigInteger", new BigInteger("12345678901234567890123"));
    map.put("double", 2.5);
    map.put("boolean", true);
    map.put("null", null);
    map.put("date", Date.from(Instant.parse("2001-12-15T02:59:43.10Z")));
    map.put("binary", "hello".getBytes(StandardCharsets.UTF_8));
    map.put("set", new LinkedHashSet<>(List.of("a", "b")));
    map.put(1, "integer key");
    map.put("nested", new ArrayList<>(List.of(Map.of("k", List.of()), List.of(1.5))));

    assertThat(JsonTrees.fromObject(map)).isEqualTo(MAPPER.valueToTree(map));
    assertThat(JsonTrees.fromObject(null)).isEqualTo(MAPPER.valueToTree(null));
  }
}
