package dev.gokhun.convert.lib;

import static com.fasterxml.jackson.core.JsonEncoding.UTF8;
import static com.fasterxml.jackson.dataformat.csv.CsvGenerator.Feature.ALWAYS_QUOTE_STRINGS;
import static com.fasterxml.jackson.dataformat.yaml.YAMLGenerator.Feature.INDENT_ARRAYS;
import static com.fasterxml.jackson.dataformat.yaml.YAMLGenerator.Feature.INDENT_ARRAYS_WITH_INDICATOR;
import static com.fasterxml.jackson.dataformat.yaml.YAMLGenerator.Feature.MINIMIZE_QUOTES;
import static dev.gokhun.convert.lib.ConversionUtil.FileType.fromFileExtension;
import static java.lang.Character.isSpaceChar;
import static java.lang.Character.isWhitespace;
import static java.util.Objects.requireNonNull;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.dataformat.csv.CsvFactory;
import com.fasterxml.jackson.dataformat.csv.CsvSchema;
import com.fasterxml.jackson.dataformat.javaprop.JavaPropsFactory;
import com.fasterxml.jackson.dataformat.toml.TomlFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.composer.Composer;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.parser.ParserImpl;
import org.yaml.snakeyaml.reader.StreamReader;
import org.yaml.snakeyaml.reader.UnicodeReader;
import org.yaml.snakeyaml.resolver.Resolver;

final class ConversionUtil {
  // Formats are read and written with jackson-core streaming factories plus JsonTrees instead of
  // ObjectMapper subclasses. ObjectMapper drags all of jackson-databind's reflective bean
  // (de)serialization into the native image even though only JsonNode trees are converted.
  // Shared CSV factory to keep a single instance on the image heap.
  private static final CsvFactory CSV_FACTORY =
      CsvFactory.builder().enable(ALWAYS_QUOTE_STRINGS).build();
  private static final CsvSchema CSV_BASE_SCHEMA = CsvSchema.emptySchema().withHeader();
  private static final char HORIZONTAL_TABULATION = '\t';

  private ConversionUtil() {}

  interface Reader {
    JsonNode read(File file) throws IOException;
  }

  interface Writer {
    void write(File file, JsonNode jsonNode) throws IOException;
  }

  static String getFileExtension(String fileName) {
    var lastDot = fileName.lastIndexOf('.');
    if (lastDot == -1 || lastDot == fileName.length() - 1) {
      return "";
    }
    return fileName.substring(lastDot + 1);
  }

  @SuppressWarnings("ImmutableEnumChecker")
  enum FileType {
    CSV(Set.of("csv")) {
      @Override
      Reader reader(ConversionOptions options) {
        return file -> readDelimited(file, options.csvSeparator());
      }

      @Override
      Writer writer(ConversionOptions options) {
        return (file, jsonNode) -> writeDelimited(file, jsonNode, options.csvSeparator());
      }
    },
    TSV(Set.of("tsv")) {
      @Override
      Reader reader(ConversionOptions options) {
        return file -> readDelimited(file, HORIZONTAL_TABULATION);
      }

      @Override
      Writer writer(ConversionOptions options) {
        return (file, jsonNode) -> writeDelimited(file, jsonNode, HORIZONTAL_TABULATION);
      }
    },
    JSON(Set.of("json")) {
      private static final JsonFactory FACTORY = new JsonFactory();

      @Override
      Reader reader(ConversionOptions options) {
        return file -> JsonTrees.read(FACTORY.createParser(file));
      }

      @Override
      Writer writer(ConversionOptions options) {
        return (file, jsonNode) -> {
          var generator = FACTORY.createGenerator(file, UTF8);
          if (options.pretty()) {
            generator.setPrettyPrinter(new DefaultPrettyPrinter());
          }
          JsonTrees.write(generator, jsonNode);
        };
      }
    },
    PROPERTIES(Set.of("properties")) {
      private static final JavaPropsFactory FACTORY = new JavaPropsFactory();

      @Override
      Reader reader(ConversionOptions options) {
        return file -> JsonTrees.read(FACTORY.createParser(file));
      }

      @Override
      Writer writer(ConversionOptions options) {
        return (file, jsonNode) -> JsonTrees.write(FACTORY.createGenerator(file, UTF8), jsonNode);
      }
    },
    TOML(Set.of("toml")) {
      private static final TomlFactory FACTORY = new TomlFactory();

      @Override
      Reader reader(ConversionOptions options) {
        return file -> JsonTrees.read(FACTORY.createParser(file));
      }

      @Override
      Writer writer(ConversionOptions options) {
        return (file, jsonNode) -> JsonTrees.write(FACTORY.createGenerator(file, UTF8), jsonNode);
      }
    },
    YAML(Set.of("yaml", "yml")) {
      @Override
      Reader reader(ConversionOptions options) {
        // Use SnakeYAML directly so anchors/aliases resolve to their values.
        // Jackson's YAML parser keeps alias names (e.g. "*foo") instead.
        return ConversionUtil::readYaml;
      }

      @Override
      Writer writer(ConversionOptions options) {
        return (file, jsonNode) -> JsonTrees.write(
            YAMLFactory.builder()
                .configure(INDENT_ARRAYS, options.indentYaml())
                .configure(INDENT_ARRAYS_WITH_INDICATOR, options.indentYaml())
                .configure(MINIMIZE_QUOTES, options.minimizeYamlQuotes())
                .build()
                .createGenerator(file, UTF8),
            jsonNode);
      }
    };

    private final Set<String> extensions;

    FileType(Set<String> extensions) {
      this.extensions = extensions;
    }

    abstract Reader reader(ConversionOptions options);

    abstract Writer writer(ConversionOptions options);

    static FileType fromFileExtension(String fileExtension) {
      if (fileExtension == null || fileExtension.isBlank()) {
        throw new IllegalArgumentException("File type could not be determined!");
      }
      return Arrays.stream(values())
          .filter(f -> f.extensions.contains(fileExtension.toLowerCase(Locale.ENGLISH)))
          .findAny()
          .orElseThrow(() ->
              new IllegalArgumentException("Unsupported file type! [%s]".formatted(fileExtension)));
    }
  }

  record ConversionOptions(
      char csvSeparator,
      boolean pretty,
      boolean indentYaml,
      boolean minimizeYamlQuotes,
      boolean deduplicateKeys) {
    ConversionOptions {
      if (isWhitespace(csvSeparator) || isSpaceChar(csvSeparator)) {
        throw new IllegalArgumentException("CSV separator can not be blank or whitespace!");
      }
    }

    static Builder builder() {
      return new Builder();
    }

    static final class Builder {
      private char csvSeparator;
      private boolean pretty;
      private boolean indentYaml;
      private boolean minimizeYamlQuotes;
      private boolean deduplicateKeys;

      private Builder() {}

      Builder setCsvSeparator(char csvSeparator) {
        this.csvSeparator = csvSeparator;
        return this;
      }

      Builder setPretty(boolean pretty) {
        this.pretty = pretty;
        return this;
      }

      Builder setIndentYaml(boolean indentYaml) {
        this.indentYaml = indentYaml;
        return this;
      }

      Builder setMinimizeYamlQuotes(boolean minimizeYamlQuotes) {
        this.minimizeYamlQuotes = minimizeYamlQuotes;
        return this;
      }

      Builder setDeduplicateKeys(boolean deduplicateKeys) {
        this.deduplicateKeys = deduplicateKeys;
        return this;
      }

      ConversionOptions build() {
        return new ConversionOptions(
            this.csvSeparator,
            this.pretty,
            this.indentYaml,
            this.minimizeYamlQuotes,
            this.deduplicateKeys);
      }
    }
  }

  static JsonNode deduplicateKeys(JsonNode original) {
    if (original.isArray()) {
      var factory = JsonNodeFactory.instance;
      var deduplicated = factory.objectNode();

      var it = original.elements();
      var keys = deduplicated.putArray("keys");
      var values = deduplicated.putArray("values");
      while (it.hasNext()) {
        var next = it.next();
        if (keys.isEmpty()) {
          var names = new ArrayList<String>();
          next.fieldNames().forEachRemaining(names::add);
          keys.addAll(names.stream().map(TextNode::valueOf).toList());
        }
        var value = values.addArray();
        keys.forEach(key -> value.add(next.get(key.asText())));
      }
      return deduplicated;
    }

    return original;
  }

  private static JsonNode readYaml(File file) throws IOException {
    // Same as `new Yaml().load(...)`, but with SafeConstructor and without the Yaml facade, which
    // would also build a bean Constructor/Representer (java.beans introspection) we never use.
    var loaderOptions = new LoaderOptions();
    var constructor = new SafeConstructor(loaderOptions);
    try (var reader = new UnicodeReader(Files.newInputStream(file.toPath()))) {
      constructor.setComposer(new Composer(
          new ParserImpl(new StreamReader(reader), loaderOptions), new Resolver(), loaderOptions));
      return JsonTrees.fromObject(constructor.getSingleData(Object.class));
    }
  }

  private static JsonNode readDelimited(File file, char separator) throws IOException {
    var result = JsonNodeFactory.instance.arrayNode();
    try (var parser = CSV_FACTORY.createParser(file)) {
      parser.setSchema(CSV_BASE_SCHEMA.withColumnSeparator(separator));
      for (var token = parser.nextToken(); token != null; token = parser.nextToken()) {
        result.add(JsonTrees.readValue(parser, token));
      }
    }
    return result;
  }

  private static void writeDelimited(File file, JsonNode jsonNode, char separator)
      throws IOException {
    var csvSchemaBuilder = CsvSchema.builder();
    var firstObject = jsonNode instanceof ArrayNode ? jsonNode.elements().next() : jsonNode;
    firstObject.fieldNames().forEachRemaining(csvSchemaBuilder::addColumn);
    var generator = CSV_FACTORY.createGenerator(file, UTF8);
    generator.setSchema(csvSchemaBuilder.build().withColumnSeparator(separator).withHeader());
    JsonTrees.write(generator, jsonNode);
  }

  // TODO Just a dummy implementation for now. Consider using java.nio.
  static void convert(File input, File output, ConversionOptions options) throws IOException {
    requireNonNull(input);
    requireNonNull(output);

    var reader = fromFileExtension(getFileExtension(input.getName())).reader(options);
    var writer = fromFileExtension(getFileExtension(output.getName())).writer(options);

    var data = reader.read(input);
    writer.write(output, options.deduplicateKeys() ? deduplicateKeys(data) : data);
  }
}
