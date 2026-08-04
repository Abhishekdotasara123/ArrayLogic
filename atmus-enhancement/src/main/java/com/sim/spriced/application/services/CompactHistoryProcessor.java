package com.sim.spriced.application.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Component
public class CompactHistoryProcessor {

    private static final Logger log = LoggerFactory.getLogger(CompactHistoryProcessor.class);
    private static final String MAPPINGS = "mappings";
    private static final Set<String> CONFIG_FIELDS = Set.of("entity", "primary_key", "key_columns", "mapping_columns", "history_columns", "history_date_column", MAPPINGS);
    private static final Set<String> GENERATED_COLUMNS = Set.of(
            "uuid", "id", "created_at", "updated_at", "created_date", "updated_date",
            "created_by", "updated_by"
    );


    public Map<String, Object> prepareInsert(Map<String, Object> current, Map<String, Object> request, Config config) {
        return prepareMutation(current, request, config, OffsetDateTime.now().toString()).data();
    }

    /**
     * Applies the request to the latest row and decides whether it is a new history version
     * or an in-place update. Only changed configured history columns create a new version.
     */
    public Mutation prepareMutation(Map<String, Object> current, Map<String, Object> request, Config config, String currentDateTime) {

        log.debug("Preparing history insert. entity={}, currentColumns={}, requestColumns={}, " + "keyColumns={}, mappingColumns={}", config.entity(), current.keySet(),
                request.keySet(), config.keyColumns(), config.mappingColumns());

        List<Map<String, Object>> updates = readUpdates(request, config);
        log.debug("Resolved mapping updates. entity={}, updateCount={}", config.entity(), updates.size());

        Map<String, Object> next = new LinkedHashMap<>(current);
        copyScalarChanges(request, next, config);

        int previousCount = 0;
        int finalCount = 0;
        if (!updates.isEmpty()) {
            LinkedHashMap<MappingKey, Map<String, String>> rows = expand(next, config);
            previousCount = rows.size();
            updates.forEach(update -> overlay(rows, update, config));
            compact(next, rows, config);
            finalCount = rows.size();
        }

        boolean historyChanged = current.isEmpty() || historyChanged(current, next, request, updates, config);
        String operation = historyChanged ? "insert" : "update";
        if (historyChanged) {
            Set<String> removedGeneratedColumns = new LinkedHashSet<>(next.keySet());
            removedGeneratedColumns.retainAll(GENERATED_COLUMNS);
            GENERATED_COLUMNS.forEach(next::remove);
            next.remove(config.idColumn());
            String generatedId = generateId();
            next.put(config.idColumn(), generatedId);
            next.put(config.historyDateColumn(), currentDateTime);

            log.debug("Preparing a new history version. entity={}, removedColumns={}, " + "idColumn={}, generatedId={}, historyDateColumn={}, historyDate={}",
                    config.entity(), removedGeneratedColumns, config.idColumn(), generatedId,
                    config.historyDateColumn(), currentDateTime);
        } else {
            log.debug("Preparing in-place update of latest version. entity={}, uuid={}, " + "preservedHistoryDate={}", config.entity(), next.get("uuid"), next.get(config.historyDateColumn()));
        }
        log.info("Prepared generic history mutation. entity={}, operation={}, previousMappings={}, " + "finalMappings={}, updates={}", config.entity(), operation, previousCount, finalCount, updates.size());
        return new Mutation(operation, next);
    }


    public Map<String, Object> latestVersion(List<Map<String, Object>> rows) {
        return latestVersion(rows, "price_change_date");
    }

    /** Selects the latest version using the configured history-date column first. */
    public Map<String, Object> latestVersion(List<Map<String, Object>> rows, String historyDateColumn) {

        if (rows == null || rows.isEmpty()) {
            log.error("Cannot select latest history version because no rows were supplied");
            throw new IllegalArgumentException("Rows are required");
        }

        log.debug("Selecting latest history version. candidateCount={}", rows.size());
        Map<String, Object> latest = rows.get(0);
        for (int i = 1; i < rows.size(); i++) {
            // Prefer the later fetched row when both rows have identical/no version metadata.
            Map<String, Object> candidate = rows.get(i);
            int comparison = compareVersion(candidate, latest, historyDateColumn);
            log.debug("Compared history candidates. candidateIndex={}, candidateUuid={}, " + "currentLatestUuid={}, comparison={}", i, candidate.get("uuid"), latest.get("uuid"), comparison);
            if (comparison >= 0) latest = candidate;
        }

        return latest;
    }

    /** Copies non-configuration, non-generated scalar request fields into the cloned row. */
    private static void copyScalarChanges(Map<String, Object> request, Map<String, Object> target,
                                          Config config) {
        Set<String> compactColumns = new LinkedHashSet<>(config.keyColumns());
        compactColumns.addAll(config.mappingColumns());
        List<String> copiedColumns = new ArrayList<>();
        request.forEach((column, value) -> {
            if (!CONFIG_FIELDS.contains(column) && !GENERATED_COLUMNS.contains(column) && !column.equals(config.historyDateColumn()) && !compactColumns.contains(column)) {
                target.put(column, value);
                copiedColumns.add(column);
            }
        });
        log.debug("Copied scalar changes. entity={}, copiedColumns={}", config.entity(), copiedColumns);
    }

    /** Reads mapping updates from the mappings array or from a single top-level mapping. */
    private static List<Map<String, Object>> readUpdates(Map<String, Object> request, Config config) {
        Object mappings = request.get(MAPPINGS);
        if (mappings instanceof Collection<?> collection) {
            log.debug("Reading mappings collection. entity={}, suppliedCount={}", config.entity(), collection.size());

            List<Map<String, Object>> result = new ArrayList<>(collection.size());
            for (Object value : collection) {
                if (!(value instanceof Map<?, ?> raw)) {
                    log.error("Invalid mappings entry. entity={}, actualType={}", config.entity(), value == null ? "null" : value.getClass().getName());
                    throw new IllegalArgumentException("Every mappings entry must be an object");
                }
                Map<String, Object> mapping = new LinkedHashMap<>();
                raw.forEach((key, item) -> mapping.put(String.valueOf(key), item));
                result.add(mapping);
            }
            return result;
        }
        boolean mappingValuePresent = config.mappingColumns().stream().anyMatch(request::containsKey);
        if (!mappingValuePresent) {
            log.debug("No top-level mapping values supplied. entity={}", config.entity());
            return List.of();
        }
        boolean completeKey = hasCompleteKey(request, config.keyColumns());
        log.debug("Reading top-level mapping. entity={}, completeKey={}", config.entity(), completeKey);

        if (!completeKey) {
            throw new IllegalArgumentException("Mapping values require " + config.keyColumns());
        }
        return List.of(request);
    }

    /** Expands compact PostgreSQL-array values into rows indexed by their composite key. */
    private static LinkedHashMap<MappingKey, Map<String, String>> expand(Map<String, Object> row, Config config) {
        log.debug("Expanding compact row. entity={}, sourceColumns={}", config.entity(), row.keySet());

        LinkedHashMap<MappingKey, Map<String, String>> result = new LinkedHashMap<>();
        String leafKeyColumn = config.keyColumns().get(config.keyColumns().size() - 1);

        for (String token : tokens(row.get(leafKeyColumn))) {
            List<String> keys = parseKey(token, config.keyColumns().size());
            if (keys != null) result.putIfAbsent(new MappingKey(keys), new LinkedHashMap<>());
        }
        for (String column : config.mappingColumns()) {
            for (String token : tokens(row.get(column))) {
                ParsedValue parsed = parseValue(token, config.keyColumns().size());
                if (parsed != null) {
                    result.computeIfAbsent(new MappingKey(parsed.keys()), ignored -> new LinkedHashMap<>())
                            .put(column, parsed.value());
                } else log.warn("Ignoring malformed compact value. column={}, token={}", column, token);
            }
        }
        log.debug("Expanded compact row. entity={}, expandedMappingCount={}", config.entity(), result.size());
        return result;
    }

    /** Applies one mapping update to the expanded row identified by its composite key. */
    private static void overlay(LinkedHashMap<MappingKey, Map<String, String>> rows, Map<String, Object> update, Config config) {

        if (!hasCompleteKey(update, config.keyColumns())) {
            List<String> missingKeys = config.keyColumns().stream()
                    .filter(column -> update.get(column) == null).toList();
            log.error("Mapping update is missing key values. entity={}, missingKeyColumns={}, "
                    + "suppliedColumns={}", config.entity(), missingKeys, update.keySet());
            throw new IllegalArgumentException("Each mapping requires " + config.keyColumns());
        }
        List<String> keyValues = config.keyColumns().stream().map(column -> Objects.toString(update.get(column))).toList();
        MappingKey key = new MappingKey(keyValues);
        Map<String, String> values = rows.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
        List<String> changed = new ArrayList<>();
        for (String column : config.mappingColumns()) {
            if (update.containsKey(column)) {
                values.put(column, Objects.toString(update.get(column), null));
                changed.add(column);
            }
        }
        log.debug("Applied mapping. key={}, changedColumns={}", String.join("_", keyValues), changed);
    }

    /** Compacts expanded mapping rows back into the table's PostgreSQL-array representation. */
    private static void compact(Map<String, Object> target, LinkedHashMap<MappingKey, Map<String, String>> rows, Config config) {

        log.debug("Compacting expanded mappings. entity={}, mappingCount={}", config.entity(), rows.size());
        List<LinkedHashSet<String>> hierarchy = new ArrayList<>(config.keyColumns().size());
        config.keyColumns().forEach(ignored -> hierarchy.add(new LinkedHashSet<>()));
        Map<String, LinkedHashSet<String>> mapped = new LinkedHashMap<>();
        config.mappingColumns().forEach(column -> mapped.put(column, new LinkedHashSet<>()));

        rows.forEach((key, values) -> {
            List<String> keys = key.values();
            hierarchy.get(0).add(keys.get(0));
            for (int i = 1; i < keys.size(); i++) {
                hierarchy.get(i).add(String.join("_", keys.subList(0, i)) + ':' + keys.get(i));
            }
            String prefix = String.join("_", keys) + ':';
            config.mappingColumns().forEach(column -> {
                String value = values.get(column);
                if (value != null) mapped.get(column).add(prefix + value);
            });
        });

        for (int i = 0; i < config.keyColumns().size(); i++) {
            target.put(config.keyColumns().get(i), postgresArray(hierarchy.get(i)));
        }
        config.mappingColumns().forEach(column -> target.put(column, postgresArray(mapped.get(column))));
        log.debug("Compacted mappings. entity={}, hierarchyColumns={}, mappedColumns={}", config.entity(), config.keyColumns(), config.mappingColumns());
    }

    /** Splits a compact mapped token into its composite key and mapped value. */
    private static ParsedValue parseValue(String token, int keyCount) {
        int separator = token.lastIndexOf(':');
        if (separator <= 0 || separator == token.length() - 1) return null;
        List<String> keys = parseKey(token.substring(0, separator), keyCount);
        return keys == null ? null : new ParsedValue(keys, token.substring(separator + 1));
    }

    /** Normalizes colon/underscore key formats and returns exactly the expected key parts. */
    private static List<String> parseKey(String token, int keyCount) {
        String[] parts = token.replace(':', '_').split("_", keyCount);
        return parts.length == keyCount ? List.of(parts) : null;
    }

    /** Converts collections, Java arrays, or PostgreSQL-array text into individual tokens. */
    private static List<String> tokens(Object raw) {
        if (raw == null) return List.of();
        if (raw instanceof Collection<?> values) {
            return values.stream().filter(Objects::nonNull).map(String::valueOf).toList();
        }
        if (raw.getClass().isArray()) {
            List<String> result = new ArrayList<>(Array.getLength(raw));
            for (int i = 0; i < Array.getLength(raw); i++) result.add(String.valueOf(Array.get(raw, i)));
            return result;
        }
        String value = String.valueOf(raw).trim();
        if (value.startsWith("{") && value.endsWith("}")) value = value.substring(1, value.length() - 1);
        if (value.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (c == ',' && !quoted) { addToken(result, token); token.setLength(0); }
            else token.append(c);
        }
        addToken(result, token);
        return result;
    }

    /** Adds a non-blank parsed token to the destination collection. */
    private static void addToken(List<String> result, StringBuilder token) {
        String value = token.toString().trim();
        if (!value.isEmpty()) result.add(value);
    }

    /** Serializes values into an escaped PostgreSQL-array literal. */
    private static String postgresArray(Collection<String> values) {
        StringBuilder result = new StringBuilder(values.size() * 24 + 2).append('{');
        boolean first = true;
        for (String value : values) {
            if (!first) result.append(',');
            first = false;
            result.append('"').append(value.replace("\\", "\\\\").replace("\"", "\\\""))
                    .append('"');
        }
        return result.append('}').toString();
    }

    /** Compares two history rows by effective timestamp and then by numeric/text version. */
    private static int compareVersion(Map<String, Object> left, Map<String, Object> right,
                                      String historyDateColumn) {
        int historyDateResult = compareNullableTimestamps(left.get(historyDateColumn),
                right.get(historyDateColumn));
        if (historyDateResult != 0) return historyDateResult;

        String leftTimestamp = effectiveTimestamp(left);
        String rightTimestamp = effectiveTimestamp(right);
        if (leftTimestamp != null || rightTimestamp != null) {
            if (leftTimestamp == null) return -1;
            if (rightTimestamp == null) return 1;
            int timestampResult = leftTimestamp.compareTo(rightTimestamp);
            if (timestampResult != 0) return timestampResult;
        }

        Object leftVersion = left.get("version"), rightVersion = right.get("version");
        if (leftVersion == null && rightVersion == null) return 0;
        if (leftVersion == null) return -1;
        if (rightVersion == null) return 1;
        try {
            return new BigDecimal(String.valueOf(leftVersion))
                    .compareTo(new BigDecimal(String.valueOf(rightVersion)));
        } catch (NumberFormatException ignored) {
            return String.valueOf(leftVersion).compareTo(String.valueOf(rightVersion));
        }
    }

    /** Compares optional ISO date-time values, placing a populated and later value first. */
    private static int compareNullableTimestamps(Object left, Object right) {
        if (left == null && right == null) return 0;
        if (left == null) return -1;
        if (right == null) return 1;
        String leftText = String.valueOf(left);
        String rightText = String.valueOf(right);
        try {
            return OffsetDateTime.parse(leftText).compareTo(OffsetDateTime.parse(rightText));
        } catch (DateTimeParseException ignored) {
            return leftText.compareTo(rightText);
        }
    }

    /** Checks requested historical scalar and mapping values for an actual value change. */
    private static boolean historyChanged(Map<String, Object> current, Map<String, Object> next, Map<String, Object> request, List<Map<String, Object>> updates, Config config) {

        Set<String> mappingHistoryColumns = new LinkedHashSet<>(config.mappingColumns());
        mappingHistoryColumns.retainAll(config.historyColumns());

        if (!updates.isEmpty() && !mappingHistoryColumns.isEmpty()) {

            Map<MappingKey, Map<String, String>> before = expand(current, config);
            Map<MappingKey, Map<String, String>> after = expand(next, config);
            for (Map<String, Object> update : updates) {
                MappingKey key = new MappingKey(config.keyColumns().stream()
                        .map(column -> Objects.toString(update.get(column))).toList());
                for (String column : mappingHistoryColumns) {
                    if (update.containsKey(column)
                            && !Objects.equals(valueAt(before, key, column),
                            valueAt(after, key, column))) {
                        log.debug("Detected historical mapping change. entity={}, key={}, column={}", config.entity(), String.join("_", key.values()), column);
                        return true;
                    }
                }
            }
        }

        for (String column : config.historyColumns()) {
            if (!config.mappingColumns().contains(column) && request.containsKey(column)
                    && !Objects.equals(current.get(column), next.get(column))) {
                log.debug("Detected historical scalar change. entity={}, column={}", config.entity(), column);
                return true;
            }
        }
        return false;
    }

    /** Returns a mapped value for one composite key and column. */
    private static String valueAt(Map<MappingKey, Map<String, String>> rows, MappingKey key,
                                  String column) {
        Map<String, String> values = rows.get(key);
        return values == null ? null : values.get(column);
    }

    /** Generates the platform-style 24-character uppercase identifier used for new rows. */
    private static String generateId() {
        return UUID.randomUUID().toString().replace("-", "")
                .substring(0, 24).toUpperCase(Locale.ROOT);
    }

    /** Returns the later available created or updated timestamp for a row. */
    private static String effectiveTimestamp(Map<String, Object> row) {
        Object created = firstNonNull(row.get("created_date"), row.get("created_at"));
        Object updated = firstNonNull(row.get("updated_date"), row.get("updated_at"));
        if (created == null) return Objects.toString(updated, null);
        if (updated == null) return String.valueOf(created);
        String createdText = String.valueOf(created);
        String updatedText = String.valueOf(updated);
        return createdText.compareTo(updatedText) >= 0 ? createdText : updatedText;
    }

    /** Returns the first argument when present; otherwise returns the second argument. */
    private static Object firstNonNull(Object first, Object second) {
        return first != null ? first : second;
    }

    /** Checks that every configured composite-key column has a non-null value. */
    private static boolean hasCompleteKey(Map<String, ?> value, List<String> columns) {
        return columns.stream().allMatch(column -> value.get(column) != null);
    }

    /** Validates and converts a required request array into an immutable string list. */
    private static List<String> stringList(Object raw, String field) {
        if (!(raw instanceof Collection<?> values) || values.isEmpty()) {
            log.error("Invalid configuration list. field={}, actualType={}, valuePresent={}", field, raw == null ? "null" : raw.getClass().getName(), raw != null);
            throw new IllegalArgumentException("'" + field + "' must be a non-empty array");
        }
        return values.stream().map(String::valueOf).toList();
    }

    public record Config(String entity, String primaryKey, List<String> keyColumns,
                         List<String> mappingColumns, List<String> historyColumns,
                         String historyDateColumn, String idColumn) {
        public Config(String entity, String primaryKey, List<String> keyColumns,
                      List<String> mappingColumns) {
            this(entity, primaryKey, keyColumns, mappingColumns, mappingColumns,
                    "price_change_date", "uuid");
        }

        public Config(String entity, String primaryKey, List<String> keyColumns,
                      List<String> mappingColumns, List<String> historyColumns,
                      String historyDateColumn) {
            this(entity, primaryKey, keyColumns, mappingColumns, historyColumns,
                    historyDateColumn, "uuid");
        }

        public Config {
            if (entity == null || entity.isBlank()) throw new IllegalArgumentException("entity is required");
            if (primaryKey == null || primaryKey.isBlank()) throw new IllegalArgumentException("primaryKey is required");
            if (keyColumns == null || keyColumns.isEmpty()) throw new IllegalArgumentException("keyColumns are required");
            if (mappingColumns == null || mappingColumns.isEmpty()) throw new IllegalArgumentException("mappingColumns are required");
            if (historyColumns == null || historyColumns.isEmpty()) throw new IllegalArgumentException("historyColumns are required");
            if (historyDateColumn == null || historyDateColumn.isBlank()) throw new IllegalArgumentException("historyDateColumn is required");
            if (idColumn == null || idColumn.isBlank()) throw new IllegalArgumentException("idColumn is required");
            keyColumns = List.copyOf(keyColumns);
            mappingColumns = List.copyOf(mappingColumns);
            historyColumns = List.copyOf(historyColumns);
        }

        /** Parses and validates the generic table configuration from requestData. */
        public static Config from(Map<String, Object> request) {
            if (request == null) {
                log.error("Cannot parse history configuration because requestData is null");
                throw new IllegalArgumentException("Request data is required");
            }
            return from(request, stringList(request.get("mapping_columns"), "mapping_columns"),
                    "price_change_date");
        }

        /** Combines request table metadata with the resource-defined history policy. */
        public static Config from(Map<String, Object> request, List<String> historyColumns,
                                  String historyDateColumn) {
            return from(request, historyColumns, historyDateColumn, "uuid");
        }

        /** Combines request metadata with resource-defined history and identifier policy. */
        public static Config from(Map<String, Object> request, List<String> historyColumns,
                                  String historyDateColumn, String idColumn) {
            if (request == null) {
                log.error("Cannot parse history configuration because requestData is null");
                throw new IllegalArgumentException("Request data is required");
            }
            log.debug("Parsing history configuration. requestColumns={}", request.keySet());
            Config config = new Config(Objects.toString(request.get("entity"), null),
                    Objects.toString(request.get("primary_key"), null),
                    stringList(request.get("key_columns"), "key_columns"),
                    stringList(request.get("mapping_columns"), "mapping_columns"),
                    historyColumns, historyDateColumn, idColumn);
            log.debug("Parsed history configuration. entity={}, primaryKey={}, keyColumns={}, "
                            + "mappingColumns={}", config.entity(), config.primaryKey(),
                    config.keyColumns(), config.mappingColumns());
            return config;
        }
    }

    public record Mutation(String operation, Map<String, Object> data) { }

    private record MappingKey(List<String> values) {
        private MappingKey { values = List.copyOf(values); }
    }
    private record ParsedValue(List<String> keys, String value) { }
}
