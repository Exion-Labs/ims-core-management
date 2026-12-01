package com.ims.common.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Computes structured field-level diffs between JSON snapshots and flattens snapshot trees
 * into ordered property rows for detail views.
 */
public final class JsonChanges {

    public record FieldDiff(String field, Object from, Object to) {}

    public record AuditPropertyDto(String name, Object before, Object after, boolean changed) {}

    private JsonChanges() {
    }

    /**
     * Computes diffs between {@code before} and {@code after} JSON trees.
     * Returns an empty list when either side is null (CREATE / DELETE).
     */
    public static List<FieldDiff> diff(JsonNode before, JsonNode after) {
        if (before == null || before.isNull() || after == null || after.isNull()) {
            return List.of();
        }
        List<FieldDiff> diffs = new ArrayList<>();
        diffNodes("", before, after, diffs);
        return List.copyOf(diffs);
    }

    /**
     * Flattens {@code before} and {@code after} trees into ordered property rows,
     * preserving field order from {@code after} (then any removed keys from {@code before}).
     */
    public static List<AuditPropertyDto> flattenProperties(JsonNode before, JsonNode after, Set<String> changedPaths) {
        Map<String, Object> beforeMap = new LinkedHashMap<>();
        Map<String, Object> afterMap = new LinkedHashMap<>();
        if (before != null && !before.isNull()) {
            flattenNode("", before, beforeMap);
        }
        if (after != null && !after.isNull()) {
            flattenNode("", after, afterMap);
        }

        Set<String> allKeys = new LinkedHashSet<>(afterMap.keySet());
        allKeys.addAll(beforeMap.keySet());

        List<AuditPropertyDto> result = new ArrayList<>(allKeys.size());
        Set<String> safeChanged = changedPaths != null ? changedPaths : Set.of();
        for (String key : allKeys) {
            Object b = beforeMap.get(key);
            Object a = afterMap.get(key);
            boolean changed = safeChanged.contains(key);
            result.add(new AuditPropertyDto(key, b, a, changed));
        }
        return List.copyOf(result);
    }

    public static Map<String, Object> toMapOrNull(ObjectMapper mapper, JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = mapper.convertValue(node, Map.class);
        return map;
    }

    private static void diffNodes(String path, JsonNode before, JsonNode after, List<FieldDiff> diffs) {
        boolean beforeMissing = before == null || before.isNull() || before.isMissingNode();
        boolean afterMissing = after == null || after.isNull() || after.isMissingNode();

        if (beforeMissing && afterMissing) {
            return;
        }
        if (beforeMissing) {
            if (after.isObject() || after.isArray()) {
                Map<String, Object> flat = new LinkedHashMap<>();
                flattenNode(path, after, flat);
                for (Map.Entry<String, Object> entry : flat.entrySet()) {
                    diffs.add(new FieldDiff(entry.getKey(), null, entry.getValue()));
                }
            } else {
                diffs.add(new FieldDiff(path, null, extractScalar(after)));
            }
            return;
        }
        if (afterMissing) {
            if (before.isObject() || before.isArray()) {
                Map<String, Object> flat = new LinkedHashMap<>();
                flattenNode(path, before, flat);
                for (Map.Entry<String, Object> entry : flat.entrySet()) {
                    diffs.add(new FieldDiff(entry.getKey(), entry.getValue(), null));
                }
            } else {
                diffs.add(new FieldDiff(path, extractScalar(before), null));
            }
            return;
        }

        if (before.isObject() && after.isObject()) {
            Set<String> keys = new LinkedHashSet<>();
            Iterator<String> afterIt = after.fieldNames();
            while (afterIt.hasNext()) {
                keys.add(afterIt.next());
            }
            Iterator<String> beforeIt = before.fieldNames();
            while (beforeIt.hasNext()) {
                keys.add(beforeIt.next());
            }
            for (String key : keys) {
                String childPath = path.isEmpty() ? key : path + "." + key;
                diffNodes(childPath, before.get(key), after.get(key), diffs);
            }
            return;
        }

        if (before.isArray() && after.isArray()) {
            int max = Math.max(before.size(), after.size());
            for (int i = 0; i < max; i++) {
                String childPath = path + "[" + i + "]";
                JsonNode bElem = i < before.size() ? before.get(i) : null;
                JsonNode aElem = i < after.size() ? after.get(i) : null;
                diffNodes(childPath, bElem, aElem, diffs);
            }
            return;
        }

        Object bVal = extractScalar(before);
        Object aVal = extractScalar(after);
        if (!valuesEqual(bVal, aVal)) {
            diffs.add(new FieldDiff(path, bVal, aVal));
        }
    }

    private static void flattenNode(String path, JsonNode node, Map<String, Object> out) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            if (!path.isEmpty()) {
                out.put(path, null);
            }
            return;
        }
        if (node.isObject()) {
            if (node.isEmpty() && !path.isEmpty()) {
                out.put(path, Map.of());
                return;
            }
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String childPath = path.isEmpty() ? entry.getKey() : path + "." + entry.getKey();
                flattenNode(childPath, entry.getValue(), out);
            }
            return;
        }
        if (node.isArray()) {
            if (node.isEmpty() && !path.isEmpty()) {
                out.put(path, List.of());
                return;
            }
            for (int i = 0; i < node.size(); i++) {
                flattenNode(path + "[" + i + "]", node.get(i), out);
            }
            return;
        }
        out.put(path, extractScalar(node));
    }

    private static Object extractScalar(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber()) {
            return node.longValue();
        }
        if (node.isFloatingPointNumber() || node.isBigDecimal()) {
            return node.decimalValue();
        }
        if (node.isTextual()) {
            return node.textValue();
        }
        return node.toString();
    }

    private static boolean valuesEqual(Object a, Object b) {
        if (Objects.equals(a, b)) {
            return true;
        }
        if (a instanceof Number && b instanceof Number) {
            try {
                BigDecimal bdA = new BigDecimal(a.toString());
                BigDecimal bdB = new BigDecimal(b.toString());
                return bdA.compareTo(bdB) == 0;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }
}
