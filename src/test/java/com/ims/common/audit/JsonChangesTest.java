package com.ims.common.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class JsonChangesTest {

    private final ObjectMapper mapper = new ObjectMapper();

    record LineSnap(String sku, BigDecimal quantity) {}
    record OrderSnap(String ref, BigDecimal total, List<LineSnap> lines) {}

    @Test
    void diffReturnsEmptyWhenBeforeOrAfterIsNull() {
        JsonNode node = mapper.valueToTree(Map.of("name", "Widget"));
        assertThat(JsonChanges.diff(null, node)).isEmpty();
        assertThat(JsonChanges.diff(node, null)).isEmpty();
    }

    @Test
    void diffNormalizesBigDecimalScalesAndTracksNestedAndArrayPaths() {
        OrderSnap before = new OrderSnap("SO-1", new BigDecimal("10.00"), List.of(new LineSnap("P1", new BigDecimal("2"))));
        OrderSnap after = new OrderSnap("SO-1", new BigDecimal("10.0000"), List.of(new LineSnap("P1", new BigDecimal("5")), new LineSnap("P2", new BigDecimal("1"))));

        List<JsonChanges.FieldDiff> diffs = JsonChanges.diff(mapper.valueToTree(before), mapper.valueToTree(after));
        assertThat(diffs)
                .extracting(JsonChanges.FieldDiff::field)
                .containsExactly("lines[0].quantity", "lines[1].sku", "lines[1].quantity");
    }

    @Test
    void flattenPropertiesPreservesOrderAndMarksChangedFields() {
        OrderSnap before = new OrderSnap("SO-1", new BigDecimal("10"), List.of(new LineSnap("P1", new BigDecimal("2"))));
        OrderSnap after = new OrderSnap("SO-1", new BigDecimal("20"), List.of(new LineSnap("P1", new BigDecimal("5"))));

        JsonNode bNode = mapper.valueToTree(before);
        JsonNode aNode = mapper.valueToTree(after);
        List<JsonChanges.FieldDiff> diffs = JsonChanges.diff(bNode, aNode);
        Set<String> changed = diffs.stream().map(JsonChanges.FieldDiff::field).collect(java.util.stream.Collectors.toSet());

        List<JsonChanges.AuditPropertyDto> props = JsonChanges.flattenProperties(bNode, aNode, changed);
        assertThat(props).extracting(JsonChanges.AuditPropertyDto::name)
                .containsExactly("ref", "total", "lines[0].sku", "lines[0].quantity");
        assertThat(props.get(0).changed()).isFalse();
        assertThat(props.get(1).changed()).isTrue();
        assertThat(props.get(3).changed()).isTrue();
    }
}
