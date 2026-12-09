package com.simplehearing.attendance.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * An enrolled face as stored on the user: the model that produced the numbers, and one or more samples. Numbers from
 * different models are not comparable even though both are 128 long, so the model travels with them.
 *
 * <p>Stored forms: {@code {"model":"sface","samples":[[…],…]}} (current), a bare list of samples or a flat single vector
 * (older enrolments — all made with the original {@code dlib} model).
 */
public final class FaceTemplates {

    public static final String DLIB = "dlib";
    public static final String SFACE = "sface";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Template(String model, List<List<Double>> samples) {}

    private FaceTemplates() {}

    /** The model a request claims its numbers came from; absent means the original dlib model (older clients). */
    public static String normaliseModel(String claimed) {
        return SFACE.equalsIgnoreCase(claimed) ? SFACE : DLIB;
    }

    public static Template parse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.isObject()) {
                return new Template(normaliseModel(root.path("model").asText(null)),
                        MAPPER.convertValue(root.path("samples"), new TypeReference<List<List<Double>>>() {}));
            }
            if (root.isArray() && root.size() > 0 && root.get(0).isArray()) {
                return new Template(DLIB, MAPPER.convertValue(root, new TypeReference<List<List<Double>>>() {}));
            }
            if (root.isArray()) {
                List<List<Double>> one = new ArrayList<>();
                one.add(MAPPER.convertValue(root, new TypeReference<List<Double>>() {}));
                return new Template(DLIB, one);
            }
        } catch (Exception ignored) {
            // unreadable — treated as not enrolled
        }
        return null;
    }

    /** The model of a stored template, or null when none is stored. */
    public static String modelOf(String json) {
        Template t = parse(json);
        return t == null ? null : t.model();
    }

    public static String serialise(String model, List<List<Double>> samples) throws Exception {
        return MAPPER.writeValueAsString(java.util.Map.of("model", normaliseModel(model), "samples", samples));
    }
}
