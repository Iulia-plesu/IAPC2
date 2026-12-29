package com.example.rag.mcpkbserver.tool;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * A JSON Schema file from the classpath. The same file is published to clients in tools/list and
 * used to validate calls, so what is documented and what is enforced can never differ.
 */
public final class ToolSchema {

    private static final JsonMapper JSON = JsonMapper.shared();

    private final Map<String, Object> definition;
    private final Schema validator;

    private ToolSchema(JsonNode schema) {
        this.definition = JSON.convertValue(schema, new TypeReference<>() { });
        this.validator = SchemaRegistry.withDefaultDialect(Dialects.getDraft202012()).getSchema(schema);
    }

    public static ToolSchema load(String classpathLocation) {
        try (InputStream in = new ClassPathResource(classpathLocation).getInputStream()) {
            return new ToolSchema(JSON.readTree(in));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read schema " + classpathLocation, e);
        }
    }

    public Map<String, Object> definition() {
        return definition;
    }

    /** Every violation, empty when the value is valid. */
    public List<Violation> validate(Map<String, Object> value) {
        return validator.validate(JSON.<JsonNode>valueToTree(value)).stream()
                .map(ToolSchema::violation)
                .distinct()
                .sorted(Comparator.comparing(Violation::field).thenComparing(Violation::rule))
                .toList();
    }

    /**
     * @param field   dotted path of the argument, for example {@code filter.page}
     * @param rule    the JSON Schema keyword that failed, for example {@code maximum}
     * @param message what is wrong, in words
     */
    public record Violation(String field, String rule, String message) {
    }

    private static Violation violation(Error error) {
        String field = error.getInstanceLocation().toString().replaceFirst("^/", "").replace('/', '.');
        // For a missing or unknown property the location is the parent, so add the property itself.
        if (error.getProperty() != null) {
            field = field.isEmpty() ? error.getProperty() : field + "." + error.getProperty();
        }
        return new Violation(field, error.getKeyword(), error.getMessage());
    }
}
