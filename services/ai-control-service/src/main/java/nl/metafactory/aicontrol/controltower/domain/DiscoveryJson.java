package nl.metafactory.aicontrol.controltower.domain;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

/** JSON columns of the discovery tables: question, answer and dependency lists. */
final class DiscoveryJson {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final TypeReference<List<InterviewQuestion>> QUESTIONS = new TypeReference<>() { };
    private static final TypeReference<List<InterviewAnswer>> ANSWERS = new TypeReference<>() { };
    private static final TypeReference<List<UUID>> IDS = new TypeReference<>() { };

    private DiscoveryJson() {
    }

    static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    static List<InterviewQuestion> questions(String json) {
        return read(json, QUESTIONS);
    }

    static List<InterviewAnswer> answers(String json) {
        return read(json, ANSWERS);
    }

    static List<UUID> ids(String json) {
        return read(json, IDS);
    }

    private static <T> List<T> read(String json, TypeReference<List<T>> type) {
        try {
            return List.copyOf(MAPPER.readValue(json, type));
        } catch (JacksonException e) {
            throw new IllegalStateException("Stored discovery JSON is unreadable", e);
        }
    }
}
