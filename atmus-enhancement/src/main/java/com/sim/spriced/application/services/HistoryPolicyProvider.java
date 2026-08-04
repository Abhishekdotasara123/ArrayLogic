package com.sim.spriced.application.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/** Loads per-entity history columns and history-date columns from HistoryConfig.json. */
@Component
public class HistoryPolicyProvider {

    private static final Logger log = LoggerFactory.getLogger(HistoryPolicyProvider.class);
    private static final String CONFIG_RESOURCE = "HistoryConfig.json";
    private final Map<String, HistoryPolicy> policies;

    /** Reads and validates the history policy once when the application starts. */
    public HistoryPolicyProvider(ObjectMapper objectMapper) {
        try (InputStream input = new ClassPathResource(CONFIG_RESOURCE).getInputStream()) {
            policies = Map.copyOf(objectMapper.readValue(input, new TypeReference<>() { }));
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to load " + CONFIG_RESOURCE, exception);
        }
        policies.forEach(HistoryPolicyProvider::validate);
        log.info("Loaded history policies. entities={}", policies.keySet());
    }

    /** Returns the required history policy for one configured entity. */
    public HistoryPolicy policyFor(String entity) {
        HistoryPolicy policy = policies.get(entity);
        if (policy == null) {
            throw new IllegalArgumentException("No history policy configured for entity '"
                    + entity + "' in " + CONFIG_RESOURCE);
        }
        return policy;
    }

    /** Returns the only configured policy when requestData does not specify an entity. */
    public HistoryPolicy defaultPolicy() {
        if (policies.size() != 1) {
            throw new IllegalStateException("Exactly one history policy is required when requestData "
                    + "does not contain an entity. Configured entities=" + policies.keySet());
        }
        return policies.values().iterator().next();
    }

    /** Resolves a policy without entity metadata by matching its configured primary key. */
    public HistoryPolicy policyForRequest(Map<String, Object> request) {
        List<HistoryPolicy> matches = policies.values().stream()
                .filter(policy -> request.containsKey(policy.primary_key())).toList();
        if (matches.size() == 1) return matches.get(0);
        if (matches.isEmpty() && policies.size() == 1) return defaultPolicy();
        throw new IllegalArgumentException("Unable to resolve one history policy from request "
                + "columns. Matching entities="
                + matches.stream().map(HistoryPolicy::entity).toList());
    }

    /** Ensures each resource entry has columns and a timestamp column. */
    private static void validate(String entity, HistoryPolicy policy) {
        if (policy == null || policy.entity() == null || policy.entity().isBlank()) {
            throw new IllegalStateException("entity is required for history policy '" + entity + "'");
        }
        if (!entity.equals(policy.entity())) {
            throw new IllegalStateException("History policy key '" + entity
                    + "' must match its entity value '" + policy.entity() + "'");
        }
        if (policy.primary_key() == null || policy.primary_key().isBlank()) {
            throw new IllegalStateException("primary_key is required for entity '" + entity + "'");
        }
        if (policy.key_columns() == null || policy.key_columns().isEmpty()) {
            throw new IllegalStateException("key_columns are required for entity '" + entity + "'");
        }
        if (policy.mapping_columns() == null || policy.mapping_columns().isEmpty()) {
            throw new IllegalStateException("mapping_columns are required for entity '" + entity + "'");
        }
        if (policy == null || policy.history_columns() == null
                || policy.history_columns().isEmpty()) {
            throw new IllegalStateException("history_columns are required for entity '"
                    + entity + "'");
        }
        if (policy.history_date_column() == null || policy.history_date_column().isBlank()) {
            throw new IllegalStateException("history_date_column is required for entity '"
                    + entity + "'");
        }
        if (policy.id_column() == null || policy.id_column().isBlank()) {
            throw new IllegalStateException("id_column is required for entity '" + entity + "'");
        }
    }

    public record HistoryPolicy(String entity, String primary_key, List<String> key_columns,
                                List<String> mapping_columns, List<String> history_columns,
                                String history_date_column, String id_column) {
        public HistoryPolicy {
            key_columns = key_columns == null ? null : List.copyOf(key_columns);
            mapping_columns = mapping_columns == null ? null : List.copyOf(mapping_columns);
            history_columns = history_columns == null ? null : List.copyOf(history_columns);
        }
    }
}
