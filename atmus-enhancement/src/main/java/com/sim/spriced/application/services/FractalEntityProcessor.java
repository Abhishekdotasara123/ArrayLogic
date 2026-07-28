package com.sim.spriced.application.services;

import com.google.common.collect.ArrayListMultimap;
import com.sim.spriced.platform.BusinessInterface.PlatformContext;
import com.sim.spriced.platform.BusinessInterface.TransactionData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class FractalEntityProcessor {

    private static final Logger log = LoggerFactory.getLogger(FractalEntityProcessor.class);

    // ==========================================
    // 1. UPSERT & FRACTAL BUILDER
    // ==========================================
    public TransactionData upsert(PlatformContext context, TransactionData data, String entity, String pk, List<String> fractalCols) {
        log.info("Entering upsert() - entity={}, pk={}", entity, pk);
        log.info("context={}", context);
        log.info("data={}", data);
        log.info("fractalCols={}", fractalCols);
        Map<String, Object> req = data.getRequestData();
        log.info("Request data={}", req);
        if (req == null || req.get(pk) == null) {
            log.warn("Request is null or primary key '{}' not found. Returning original TransactionData.", pk);
            log.info("Exiting upsert()");
            return data;
        }
        ArrayListMultimap<String, Object> params = ArrayListMultimap.create();
        log.info("Created params={}", params);
        params.put(pk, req.get(pk));
        log.info("Added primary key filter. params={}", params);
        log.info("Fetching existing record from DB. entity={}, params={}", entity, params);
        List<Map<String, Object>> dbList = context.fetchDataFromDB(entity, "dynamic_filter", params);
        log.info("DB response={}", dbList);

        // FIX: Safely initialize the record map to prevent duplicating raw request values
        Map<String, Object> record = new HashMap<>();
        if (dbList == null || dbList.isEmpty()) {
            record.putAll(req);
            // Strip out the raw fractal columns so buildFractal starts with a clean slate
            fractalCols.forEach(record::remove);
        } else {
            record.putAll(dbList.get(0));
        }

        log.info("Initial record={}", record);
        log.info("Starting recursive fractal build");
        buildFractal(record, req, fractalCols, 0, "");
        log.info("Fractal build completed. record={}", record);
        String operation = (dbList == null || dbList.isEmpty()) ? "insert" : "update";
        log.info("Determined operation={}", operation);
        data.setResponse(entity, List.of(Map.of("operation", operation, "data", record)));
        log.info("Response set for entity={}", entity);
        log.info("Exiting upsert()");

        return data;
    }

    // Recursively builds paths: DSN1 -> DSN1:R1 -> DSN1_R1:C1 -> DSN1_R1_C1:430
    private void buildFractal(Map<String, Object> record, Map<String, Object> req, List<String> cols, int idx, String prefix) {
        log.info("Entering buildFractal()");
        log.info("record={}", record);
        log.info("req={}", req);
        log.info("cols={}", cols);
        log.info("idx={}", idx);
        log.info("prefix={}", prefix);
        if (idx >= cols.size() || req.get(cols.get(idx)) == null) {
            log.info("Recursion termination condition met.");
            log.info("Exiting buildFractal()");
            return;
        }
        String col = cols.get(idx);
        log.info("Current column={}", col);
        String rawVal = String.valueOf(req.get(col));
        log.info("rawVal={}", rawVal);
        String fractalVal = prefix.isEmpty() ? rawVal : prefix + ":" + rawVal;
        log.info("fractalVal={}", fractalVal);
        Set<String> jvmSet = Arrays.stream(String.valueOf(record.getOrDefault(col, "{}")).replaceAll("[{}\"]", "").split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        log.info("Existing JVM set={}", jvmSet);
        jvmSet.add(fractalVal);
        log.info("Updated JVM set={}", jvmSet);
        String serializedValue = jvmSet.stream().map(v -> "\"" + v + "\"").collect(Collectors.joining(",", "{", "}"));
        log.info("Serialized fractal value={}", serializedValue);
        record.put(col, serializedValue);
        log.info("Updated record={}", record);
        String nextPrefix = fractalVal.replace(":", "_");
        log.info("Next recursion prefix={}", nextPrefix);
        buildFractal(record, req, cols, idx + 1, nextPrefix);
        log.info("Exiting buildFractal()");
    }

    // ==========================================
    // 2. STREAM FILTER & RECURSIVE KEY POPPER
    // ==========================================
//    public List<Map<String, Object>> filterAndPopKeys(org.jooq.Record row, String searchCol, String searchVal) {
//        log.info("Entering filterAndPopKeys() to de-arrayfy jOOQ record");
//        log.info("row={}", row);
//        log.info("searchCol={}", searchCol);
//        log.info("searchVal={}", searchVal);
//
//        Object rawVal = row.get(searchCol);
//        String arrayStr = (rawVal != null) ? String.valueOf(rawVal) : "{}";
//        log.info("arrayStr={}", arrayStr);
//
//        // Find ALL matching fractal paths in the array string (not just the first one)
//        List<String> matchedItems = Arrays.stream(arrayStr.replaceAll("[{}\"]", "").split(","))
//                .map(String::trim)
//                .filter(item -> item.endsWith(":" + searchVal) || item.equals(searchVal))
//                .collect(Collectors.toList());
//
//        List<Map<String, Object>> resultList = new ArrayList<>();
//
//        if (!matchedItems.isEmpty()) {
//            log.info("Found {} match(es) in array.", matchedItems.size());
//
//            // De-arrayfy: Create a distinct flat record for every match found in this grouped row
//            for (String match : matchedItems) {
//                log.info("Processing match={}", match);
//
//                List<String> poppedKeys = new LinkedList<>();
//                popKeysRecursive(match, poppedKeys);
//                log.info("Popped identifiers={}", poppedKeys);
//
//                // Extract DB fields and append the flattened identifiers
//                Map<String, Object> flattenedRecord = new HashMap<>(row.intoMap());
//                flattenedRecord.put("fractal_identifiers", poppedKeys);
//                flattenedRecord.put("matched_fractal_path", match); // Useful for debugging
//
//                resultList.add(flattenedRecord);
//            }
//        } else {
//            log.info("Row did not match.");
//        }
//
//        log.info("Exiting filterAndPopKeys() with {} de-arrayfied records", resultList.size());
//        return resultList;
//    }


    // ==========================================
    // ULTRA-FAST DE-GROUPING FILTER
    // ==========================================
    public List<Map<String, Object>> filterAndPopKeys(org.jooq.Record row, String searchCol, String searchVal, List<String> fractalCols) {
        Map<String, Object> rawBase = row.intoMap();
        if (fractalCols == null || fractalCols.isEmpty()) return Collections.emptyList();

        Object rawValObj = rawBase.get(searchCol);
        if (rawValObj == null) return Collections.emptyList();

        String arrayStr = rawValObj.toString();
        if (!arrayStr.contains(searchVal)) return Collections.emptyList();

        // ---------- 1. Prepare a reusable base template via HashMap.clone() ----------
        HashMap<String, Object> baseTemplate = (rawBase instanceof HashMap)
                ? (HashMap<String, Object>) rawBase
                : new HashMap<>(rawBase);
        // ensure it's exactly a HashMap so clone() works
        if (!(baseTemplate instanceof HashMap)) {
            baseTemplate = new HashMap<>(baseTemplate);
        }

        // ---------- 2. Pre-parse the leaf column (if needed) into a lookup map ----------
        String leafCol = fractalCols.get(fractalCols.size() - 1);
        boolean isAlreadyLeaf = searchCol.equals(leafCol);
        Map<String, List<String>> leafTokenMap = null;
        String leafStr = null;
        if (!isAlreadyLeaf) {
            Object leafRaw = rawBase.get(leafCol);
            leafStr = (leafRaw != null) ? leafRaw.toString() : "";
            leafTokenMap = parseLeafTokens(leafStr);
        }

        // ---------- 3. Scan the search column with zero‑allocation index tracking ----------
        String searchSuffix = ":" + searchVal;
        int suffixLen = searchSuffix.length();
        char[] arrChars = arrayStr.toCharArray();          // single char[] for fast access
        int arrLen = arrChars.length;

        // Result list – we don’t know the size upfront, but start with a reasonable capacity
        List<Map<String, Object>> resultList = new ArrayList<>();

        int idx = 0;
        while ((idx = arrayStr.indexOf(searchSuffix, idx)) != -1) {
            // Scan backwards to find the token start (skip delimiter)
            int start = idx;
            while (start > 0 && arrChars[start] != '"' && arrChars[start] != '{' && arrChars[start] != ',') {
                start--;
            }
            // Extract the matched path string once
            String matchedPath = new String(arrChars, start + 1, idx + suffixLen - start - 1);
            idx += suffixLen;   // advance for next search

            // ---------- 4. Immediately resolve to leaf rows ----------
            if (isAlreadyLeaf) {
                resultList.add(buildFlatRow(baseTemplate, matchedPath, fractalCols));
            } else {
                // Build lookup key for the leaf map: replace ':' with '_'
                String leafKey = matchedPath.replace(':', '_');
                List<String> leafTokens = leafTokenMap.get(leafKey);
                if (leafTokens != null && !leafTokens.isEmpty()) {
                    for (String fullLeaf : leafTokens) {
                        resultList.add(buildFlatRow(baseTemplate, fullLeaf, fractalCols));
                    }
                } else {
                    // Fallback: branch terminates early (leaf not found)
                    resultList.add(buildFlatRow(baseTemplate, matchedPath, fractalCols));
                }
            }
        }

        // ---------- 5. Fallback for exact matches without colon ----------
        if (resultList.isEmpty()) {
            if (arrayStr.contains("\"" + searchVal + "\"")
                    || arrayStr.contains("{" + searchVal + ",")
                    || arrayStr.contains("," + searchVal + "}")) {
                resultList.add(buildFlatRow(baseTemplate, searchVal, fractalCols));
            }
        }

        return resultList;
    }

    // ==========================================
// FAST LEAF TOKEN PARSER (builds a prefix -> full‑token map)
// ==========================================
    private Map<String, List<String>> parseLeafTokens(String leafStr) {
        Map<String, List<String>> map = new HashMap<>();
        if (leafStr.isEmpty()) return map;

        char[] chars = leafStr.toCharArray();
        int len = chars.length;
        int i = 0;
        // skip leading '{' if present
        if (i < len && chars[i] == '{') i++;

        while (i < len) {
            // skip whitespace and delimiters
            while (i < len && (chars[i] == ' ' || chars[i] == ',')) i++;
            if (i >= len || chars[i] == '}') break;

            // token start
            boolean quoted = (chars[i] == '"');
            int tokenStart = quoted ? i + 1 : i;
            int tokenEnd = tokenStart;

            // find end of token
            if (quoted) {
                while (tokenEnd < len && chars[tokenEnd] != '"') tokenEnd++;
                i = tokenEnd + 1;   // skip closing quote
            } else {
                while (tokenEnd < len && chars[tokenEnd] != ',' && chars[tokenEnd] != '}') tokenEnd++;
                i = tokenEnd;
            }

            // create the full token string (e.g., "DSN1_R1_PL_US_val:leafVal")
            String fullToken = new String(chars, tokenStart, tokenEnd - tokenStart);

            // locate the last colon to split into prefix and value
            int colon = fullToken.lastIndexOf(':');
            if (colon > 0) {
                String prefix = fullToken.substring(0, colon);
                map.computeIfAbsent(prefix, k -> new ArrayList<>()).add(fullToken);
            }
        }
        return map;
    }

    // ==========================================
// BUILD FLAT ROW (optimised with base‑template cloning)
// ==========================================
    private Map<String, Object> buildFlatRow(HashMap<String, Object> baseTemplate, String path, List<String> cols) {
        // Clone the base template – shallow copy of internal table, much faster than putAll()
        @SuppressWarnings("unchecked")
        HashMap<String, Object> flatRow = (HashMap<String, Object>) baseTemplate.clone();

        String[] poppedKeys = fastPopKeys(path);
        for (int i = 0; i < cols.size() && i < poppedKeys.length; i++) {
            if (poppedKeys[i] != null) {
                flatRow.put(cols.get(i), poppedKeys[i]);
            }
        }
        flatRow.put("fractal_identifiers", Arrays.asList(poppedKeys));
        flatRow.put("matched_fractal_path", path);
        return flatRow;
    }

    // ==========================================
// FAST POP KEYS (unchanged, already quite lean)
// ==========================================
    private String[] fastPopKeys(String path) {
        int count = 1;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '_' || c == ':') count++;
        }
        String[] result = new String[count];
        int colIdx = count - 1;
        int lastDelim = path.length();
        for (int i = path.length() - 1; i >= 0 && colIdx > 0; i--) {
            char c = path.charAt(i);
            if (c == ':' || c == '_') {
                result[colIdx--] = path.substring(i + 1, lastDelim);
                lastDelim = i;
            }
        }
        if (colIdx >= 0) {
            result[colIdx] = path.substring(0, lastDelim);
        }
        return result;
    }
    // ==========================================
    // HIGH-SPEED HELPER METHODS (No depth parameter)
    // ==========================================

//    private Map<String, Object> buildFlatRow(Map<String, Object> baseMap, String path, List<String> cols) {
//        // Automatically calculates size internally now
//        String[] poppedKeys = fastPopKeys(path);
//
//        Map<String, Object> flatRow = new HashMap<>(baseMap.size() + cols.size() + 2, 1.0f);
//        flatRow.putAll(baseMap);
//
//        for (int i = 0; i < cols.size() && i < poppedKeys.length; i++) {
//            if (poppedKeys[i] != null) {
//                flatRow.put(cols.get(i), poppedKeys[i]);
//            }
//        }
//
//        flatRow.put("fractal_identifiers", Arrays.asList(poppedKeys));
//        flatRow.put("matched_fractal_path", path);
//        return flatRow;
//    }

//    private String[] fastSplitPgArray(String arrayStr) {
//        if (arrayStr == null || arrayStr.length() <= 2) return new String[0];
//
//        boolean isQuoted = arrayStr.startsWith("{\"");
//        int start = isQuoted ? 2 : 1;
//        int end = arrayStr.length() - (isQuoted ? 2 : 1);
//
//        if (start >= end) return new String[0];
//
//        String inner = arrayStr.substring(start, end);
//        return isQuoted ? inner.split("\",\"") : inner.split(",");
//    }

    // Calculates its own array size on the fly
//    private String[] fastPopKeys(String path) {
//        // 1. Quick pass to count delimiters and size the array
//        int count = 1;
//        for (int i = 0; i < path.length(); i++) {
//            char c = path.charAt(i);
//            if (c == '_' || c == ':') count++;
//        }
//
//        // 2. Initialize primitive array
//        String[] result = new String[count];
//        int colIdx = count - 1;
//        int lastDelim = path.length();
//
//        // 3. Scan backwards to extract the strings
//        for (int i = path.length() - 1; i >= 0 && colIdx > 0; i--) {
//            char c = path.charAt(i);
//            if (c == ':' || c == '_') {
//                result[colIdx--] = path.substring(i + 1, lastDelim);
//                lastDelim = i;
//            }
//        }
//
//        // Capture the remaining root prefix
//        if (colIdx >= 0) {
//            result[colIdx] = path.substring(0, lastDelim);
//        }
//
//        return result;
//    }
    // ==========================================
    // HIGH-SPEED HELPER METHODS
    // ==========================================

//    // Constructs the map with pre-sized allocations to prevent resizing overhead
//    private Map<String, Object> buildFlatRow(Map<String, Object> baseMap, String path, List<String> cols, int depth) {
//        String[] poppedKeys = fastPopKeys(path, depth);
//
//        // HashMap is initialized with specific capacity for extreme speed
//        Map<String, Object> flatRow = new HashMap<>(baseMap.size() + depth + 2, 1.0f);
//        flatRow.putAll(baseMap);
//
//        for (int i = 0; i < depth && i < poppedKeys.length; i++) {
//            if (poppedKeys[i] != null) {
//                flatRow.put(cols.get(i), poppedKeys[i]);
//            }
//        }
//
//        flatRow.put("fractal_identifiers", Arrays.asList(poppedKeys));
//        flatRow.put("matched_fractal_path", path);
//        return flatRow;
//    }
//
//    // Extracts Postgres Arrays 100x faster than String.replaceAll regex
//    private String[] fastSplitPgArray(String arrayStr) {
//        if (arrayStr == null || arrayStr.length() <= 2) return new String[0];
//
//        boolean isQuoted = arrayStr.startsWith("{\"");
//        int start = isQuoted ? 2 : 1;
//        int end = arrayStr.length() - (isQuoted ? 2 : 1);
//
//        if (start >= end) return new String[0];
//
//        String inner = arrayStr.substring(start, end);
//        return isQuoted ? inner.split("\",\"") : inner.split(",");
//    }

    // Iterative primitive scanner replaces the slow Recursive method
//    private String[] fastPopKeys(String path, int expectedSize) {
//        String[] result = new String[expectedSize];
//        int colIdx = expectedSize - 1;
//        int lastDelim = path.length();
//
//        // Scan backwards using raw character evaluation
//        for (int i = path.length() - 1; i >= 0 && colIdx > 0; i--) {
//            char c = path.charAt(i);
//            if (c == ':' || c == '_') {
//                result[colIdx--] = path.substring(i + 1, lastDelim);
//                lastDelim = i;
//            }
//        }
//
//        // Capture the remaining root prefix
//        if (colIdx >= 0) {
//            result[colIdx] = path.substring(0, lastDelim);
//        }
//
//        return result;
//    }

    // Recursively pops keys backwards from a fractal string (e.g., DSN1_R1_C1:450)
//    private void popKeysRecursive(String path, List<String> result) {
//        int delimiterIdx = Math.max(path.lastIndexOf('_'), path.lastIndexOf(':'));
//        if (delimiterIdx == -1) {
//            result.add(0, path); // Base case reached
//            return;
//        }
//
//        result.add(0, path.substring(delimiterIdx + 1)); // Add popped tail
//        popKeysRecursive(path.substring(0, delimiterIdx), result); // Recurse on remaining prefix body
//    }

    // Thread-safe recursive method
//    private void popKeysRecursive(String path, List<String> result) {
//        int delimiterIdx = Math.max(path.lastIndexOf('_'), path.lastIndexOf(':'));
//        if (delimiterIdx == -1) {
//            result.add(0, path);
//            return;
//        }
//        result.add(0, path.substring(delimiterIdx + 1));
//        popKeysRecursive(path.substring(0, delimiterIdx), result);
//    }


    // Recursively pops keys backwards from a fractal string (e.g., DSN1_R1_C1:450)
//    private void popKeysRecursive(String path, List<String> result) {
//        log.info("Entering popKeysRecursive()");
//        log.info("path={}", path);
//        log.info("result={}", result);
//        int delimiterIdx = Math.max(path.lastIndexOf('_'), path.lastIndexOf(':'));
//        log.info("delimiterIdx={}", delimiterIdx);
//        if (delimiterIdx == -1) {
//            result.add(0, path);
//            log.info("Base case reached. result={}", result);
//            log.info("Exiting popKeysRecursive()");
//            return;
//        }
//        String tail = path.substring(delimiterIdx + 1);
//        log.info("tail={}", tail);
//        result.add(0, tail);
//        log.info("Updated result={}", result);
//        String remainingPath = path.substring(0, delimiterIdx);
//        log.info("remainingPath={}", remainingPath);
//        popKeysRecursive(remainingPath, result);
//        log.info("Exiting popKeysRecursive()");
//    }
}