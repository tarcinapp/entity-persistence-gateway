package com.tarcinapp.entitypersistencegateway.unit.helpers;

import com.tarcinapp.entitypersistencegateway.helpers.QueryStringTargetAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("QueryStringTargetAnalyzer Unit Tests")
class QueryStringTargetAnalyzerTest {

    private QueryStringTargetAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        analyzer = new QueryStringTargetAnalyzer();
    }

    private MultiValueMap<String, String> query(String... keyValues) {
        MultiValueMap<String, String> q = new LinkedMultiValueMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            q.add(keyValues[i], keyValues[i + 1]);
        }
        return q;
    }

    @Test
    @DisplayName("Top-level lookup filter is keyed by the property name")
    void topLevelLookupConstraint() {
        Map<String, Set<String>> result = analyzer.resolveLookupConstraints(query(
                "filter[lookup][0][prop]", "_parents",
                "filter[lookup][0][scope][where][salary]", "5000"));

        assertThat(result).containsOnlyKeys("_parents");
        assertThat(result.get("_parents")).containsExactly("salary");
    }

    @Test
    @DisplayName("Nested lookup filter is keyed by the full property path")
    void nestedLookupConstraintUsesPath() {
        Map<String, Set<String>> result = analyzer.resolveLookupConstraints(query(
                "filter[lookup][0][prop]", "_children",
                "filter[lookup][0][scope][lookup][0][prop]", "_children",
                "filter[lookup][0][scope][lookup][0][scope][where][secret]", "x"));

        assertThat(result).containsOnlyKeys("_children._children");
        assertThat(result.get("_children._children")).containsExactly("secret");
    }

    @Test
    @DisplayName("Same property name at two depths is audited independently")
    void samePropAtTwoDepthsDoesNotMerge() {
        Map<String, Set<String>> result = analyzer.resolveLookupConstraints(query(
                "filter[lookup][0][prop]", "_children",
                "filter[lookup][0][scope][where][a]", "1",
                "filter[lookup][0][scope][lookup][0][prop]", "_children",
                "filter[lookup][0][scope][lookup][0][scope][where][b]", "2"));

        assertThat(result.get("_children")).containsExactly("a");
        assertThat(result.get("_children._children")).containsExactly("b");
    }

    @Test
    @DisplayName("Lookup nested inside an include is keyed by the include relation path")
    void lookupInsideIncludeUsesRelationPath() {
        Map<String, Set<String>> result = analyzer.resolveLookupConstraints(query(
                "filter[include][0][relation]", "_lists",
                "filter[include][0][scope][lookup][0][prop]", "_children",
                "filter[include][0][scope][lookup][0][scope][where][secret]", "x"));

        assertThat(result).containsOnlyKeys("_lists._children");
        assertThat(result.get("_lists._children")).containsExactly("secret");
    }

    @Test
    @DisplayName("A where field named 'prop' is not mistaken for a lookup definition")
    void whereFieldNamedPropIsIgnored() {
        Map<String, Set<String>> result = analyzer.resolveLookupConstraints(query(
                "filter[lookup][0][prop]", "_parents",
                "filter[lookup][0][scope][where][prop]", "x"));

        assertThat(result).containsOnlyKeys("_parents");
        assertThat(result.get("_parents")).containsExactly("prop");
    }

    @Test
    @DisplayName("Lookup without where clause yields no constraints")
    void lookupWithoutWhereHasNoConstraints() {
        assertThat(analyzer.resolveLookupConstraints(query("filter[lookup][0][prop]", "_children"))).isEmpty();
    }
}
