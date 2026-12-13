package com.tarcinapp.entitypersistencegateway.unit.services;

import com.tarcinapp.entitypersistencegateway.auth.ForbiddenFieldsLibrary;
import com.tarcinapp.entitypersistencegateway.auth.ForbiddenFieldsLibrary.RecordTypeRules;
import com.tarcinapp.entitypersistencegateway.services.FieldFilterService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for FieldFilterService.
 * Tests field filtering/masking logic for different record types and scenarios.
 */
@DisplayName("FieldFilterService Unit Tests")
class FieldFilterServiceTest {

    private FieldFilterService fieldFilterService;

    @BeforeEach
    void setUp() {
        fieldFilterService = new FieldFilterService();
    }

    @Nested
    @DisplayName("Single Record Filtering Tests")
    class SingleRecordFilteringTests {

        @Test
        @DisplayName("Should remove forbidden fields from entity")
        void shouldRemoveForbiddenFieldsFromEntity() {
            // Given
            Map<String, Object> entity = createTestEntity();
            entity.put("ownerUsers", Arrays.asList("user1"));
            entity.put("_createdDateTime", "2024-01-01T00:00:00Z");
            entity.put("createdBy", "user1");

            ForbiddenFieldsLibrary library = createLibraryWithForbiddenFields(
                    "entities", null, Arrays.asList("ownerUsers", "_createdDateTime", "createdBy"));

            // When
            Object result = fieldFilterService.filterPayload(entity, library, Collections.emptyList());

            // Then
            @SuppressWarnings("unchecked")
            Map<String, Object> filtered = (Map<String, Object>) result;
            assertThat(filtered).doesNotContainKey("ownerUsers");
            assertThat(filtered).doesNotContainKey("_createdDateTime");
            assertThat(filtered).doesNotContainKey("createdBy");
            assertThat(filtered).containsKey("name");
            assertThat(filtered).containsKey("kind");
        }

        @Test
        @DisplayName("Should keep allowed fields")
        void shouldKeepAllowedFields() {
            // Given
            Map<String, Object> entity = createTestEntity();

            ForbiddenFieldsLibrary library = createLibraryWithForbiddenFields(
                    "entities", null, Arrays.asList("ownerUsers"));

            // When
            Object result = fieldFilterService.filterPayload(entity, library, Collections.emptyList());

            // Then
            @SuppressWarnings("unchecked")
            Map<String, Object> filtered = (Map<String, Object>) result;
            assertThat(filtered).containsKey("name");
            assertThat(filtered).containsKey("kind");
            assertThat(filtered).containsKey("description");
            assertThat(filtered).containsKey("id");
        }

        @Test
        @DisplayName("Should handle null library")
        void shouldHandleNullLibrary() {
            // Given
            Map<String, Object> entity = createTestEntity();

            // When
            Object result = fieldFilterService.filterPayload(entity, null, Collections.emptyList());

            // Then
            assertThat(result).isEqualTo(entity);
        }

        @Test
        @DisplayName("Should handle null payload")
        void shouldHandleNullPayload() {
            // Given
            ForbiddenFieldsLibrary library = createLibraryWithForbiddenFields(
                    "entities", null, Arrays.asList("ownerUsers"));

            // When
            Object result = fieldFilterService.filterPayload(null, library, Collections.emptyList());

            // Then
            assertThat(result).isNull();
        }
    }

    @Nested
    @DisplayName("List Filtering Tests")
    class ListFilteringTests {

        @Test
        @DisplayName("Should filter all items in a list")
        void shouldFilterAllItemsInList() {
            // Given
            List<Map<String, Object>> entities = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                Map<String, Object> entity = createTestEntity();
                entity.put("ownerUsers", Arrays.asList("user" + i));
                entities.add(entity);
            }

            ForbiddenFieldsLibrary library = createLibraryWithForbiddenFields(
                    "entities", null, Arrays.asList("ownerUsers"));

            // When
            Object result = fieldFilterService.filterPayload(entities, library, Collections.emptyList());

            // Then
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> filtered = (List<Map<String, Object>>) result;
            assertThat(filtered).hasSize(3);
            for (Map<String, Object> item : filtered) {
                assertThat(item).doesNotContainKey("ownerUsers");
                assertThat(item).containsKey("name");
            }
        }

        @Test
        @DisplayName("Should handle empty list")
        void shouldHandleEmptyList() {
            // Given
            List<Map<String, Object>> entities = new ArrayList<>();

            ForbiddenFieldsLibrary library = createLibraryWithForbiddenFields(
                    "entities", null, Arrays.asList("ownerUsers"));

            // When
            Object result = fieldFilterService.filterPayload(entities, library, Collections.emptyList());

            // Then
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> filtered = (List<Map<String, Object>>) result;
            assertThat(filtered).isEmpty();
        }
    }

    @Nested
    @DisplayName("Kind-Specific Filtering Tests")
    class KindSpecificFilteringTests {

        @Test
        @DisplayName("Should apply kind-specific rules")
        void shouldApplyKindSpecificRules() {
            // Given
            Map<String, Object> bookEntity = createTestEntity();
            bookEntity.put("_kind", "book");
            bookEntity.put("isbn", "978-0-123456-78-9");
            bookEntity.put("secretField", "hidden");

            // Create library with kind-specific rule
            ForbiddenFieldsLibrary library = createLibraryWithKindSpecificFields(
                    "entities", "book", Arrays.asList("secretField"));

            // When
            Object result = fieldFilterService.filterPayload(bookEntity, library, Collections.emptyList());

            // Then
            @SuppressWarnings("unchecked")
            Map<String, Object> filtered = (Map<String, Object>) result;
            assertThat(filtered).doesNotContainKey("secretField");
            assertThat(filtered).containsKey("isbn");
            assertThat(filtered).containsKey("name");
        }
    }

    @Nested
    @DisplayName("Nested Object Filtering Tests")
    class NestedObjectFilteringTests {

        @Test
        @DisplayName("Should filter target paths (lookups)")
        void shouldFilterTargetPaths() {
            // Given
            Map<String, Object> entity = createTestEntity();
            
            // Add nested lookup data
            Map<String, Object> author = new HashMap<>();
            author.put("_recordType", "entities");
            author.put("name", "John Doe");
            author.put("ownerUsers", Arrays.asList("author-owner"));
            entity.put("author", author);

            ForbiddenFieldsLibrary library = createLibraryWithForbiddenFields(
                    "entities", null, Arrays.asList("ownerUsers"));

            // When
            Object result = fieldFilterService.filterPayload(entity, library, Arrays.asList("author"));

            // Then
            @SuppressWarnings("unchecked")
            Map<String, Object> filtered = (Map<String, Object>) result;
            @SuppressWarnings("unchecked")
            Map<String, Object> filteredAuthor = (Map<String, Object>) filtered.get("author");
            
            assertThat(filteredAuthor).doesNotContainKey("ownerUsers");
            assertThat(filteredAuthor).containsKey("name");
        }
    }

    @Nested
    @DisplayName("Deeply Nested Include / Lookup Filtering Tests")
    class DeeplyNestedFilteringTests {

        private Map<String, Object> record(String recordType, String name) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("_recordType", recordType);
            m.put("_name", name);
            m.put("secret", "S-" + name);
            return m;
        }

        private ForbiddenFieldsLibrary libraryForbidding(String... fields) {
            ForbiddenFieldsLibrary library = new ForbiddenFieldsLibrary();
            for (String recordType : Arrays.asList("entities", "lists")) {
                RecordTypeRules rules = new RecordTypeRules();
                rules.setDefaultFields(new ArrayList<>(Arrays.asList(fields)));
                library.addRecordTypeRule(recordType, rules);
            }
            return library;
        }

        @SuppressWarnings("unchecked")
        private List<Map<String, Object>> list(Object value) {
            return (List<Map<String, Object>>) value;
        }

        @Test
        @DisplayName("Strips _recordType and forbidden fields from grandchildren of a nested lookup")
        void nestedLookupIsCleanedAtEveryDepth() {
            Map<String, Object> grandchild = record("entity", "grandchild");
            Map<String, Object> child = record("entity", "child");
            child.put("_children", new ArrayList<>(Arrays.asList(grandchild)));
            Map<String, Object> root = record("entity", "root");
            root.put("_children", new ArrayList<>(Arrays.asList(child)));

            fieldFilterService.filterPayload(root, libraryForbidding("_recordType", "secret"),
                    Arrays.asList("_children"));

            Map<String, Object> filteredChild = list(root.get("_children")).get(0);
            Map<String, Object> filteredGrandchild = list(filteredChild.get("_children")).get(0);
            assertThat(root).doesNotContainKeys("_recordType", "secret");
            assertThat(filteredChild).doesNotContainKeys("_recordType", "secret");
            assertThat(filteredGrandchild).doesNotContainKeys("_recordType", "secret");
            assertThat(filteredGrandchild).containsEntry("_name", "grandchild");
        }

        @Test
        @DisplayName("Cleans nested lookups with different props at each level")
        void nestedLookupWithDifferentPropsIsCleaned() {
            Map<String, Object> grandparent = record("list", "grandparent");
            Map<String, Object> parent = record("entity", "parent");
            parent.put("_parents", new ArrayList<>(Arrays.asList(grandparent)));
            Map<String, Object> root = record("entity", "root");
            root.put("_children", new ArrayList<>(Arrays.asList(parent)));

            fieldFilterService.filterPayload(root, libraryForbidding("_recordType", "secret"),
                    Arrays.asList("_children", "_parents"));

            Map<String, Object> filteredParent = list(root.get("_children")).get(0);
            assertThat(list(filteredParent.get("_parents")).get(0)).doesNotContainKeys("_recordType", "secret");
        }

        @Test
        @DisplayName("Cleans nested includes")
        void nestedIncludeIsCleaned() {
            Map<String, Object> inner = record("entity", "inner");
            Map<String, Object> list = record("list", "list");
            list.put("_entities", new ArrayList<>(Arrays.asList(inner)));
            Map<String, Object> root = record("entity", "root");
            root.put("_lists", new ArrayList<>(Arrays.asList(list)));

            fieldFilterService.filterPayload(root, libraryForbidding("_recordType", "secret"),
                    Arrays.asList("_lists", "_entities"));

            Map<String, Object> filteredList = list(root.get("_lists")).get(0);
            assertThat(list(filteredList.get("_entities")).get(0)).doesNotContainKeys("_recordType", "secret");
        }

        @Test
        @DisplayName("Cleans a lookup placed inside an include")
        void lookupInsideIncludeIsCleaned() {
            Map<String, Object> lookedUp = record("entity", "lookedUp");
            Map<String, Object> list = record("list", "list");
            list.put("_children", new ArrayList<>(Arrays.asList(lookedUp)));
            Map<String, Object> root = record("entity", "root");
            root.put("_lists", new ArrayList<>(Arrays.asList(list)));

            fieldFilterService.filterPayload(root, libraryForbidding("_recordType", "secret"),
                    Arrays.asList("_lists"));

            Map<String, Object> filteredList = list(root.get("_lists")).get(0);
            assertThat(list(filteredList.get("_children")).get(0)).doesNotContainKeys("_recordType", "secret");
        }

        @Test
        @DisplayName("Cleans nested records of every item in a collection response")
        void nestedRecordsInCollectionAreCleaned() {
            List<Object> roots = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                Map<String, Object> child = record("entity", "child" + i);
                Map<String, Object> root = record("entity", "root" + i);
                root.put("_children", new ArrayList<>(Arrays.asList(child)));
                roots.add(root);
            }

            fieldFilterService.filterPayload(roots, libraryForbidding("_recordType", "secret"),
                    Arrays.asList("_children"));

            for (Object root : roots) {
                @SuppressWarnings("unchecked")
                Map<String, Object> rootMap = (Map<String, Object>) root;
                assertThat(list(rootMap.get("_children")).get(0)).doesNotContainKeys("_recordType", "secret");
            }
        }

        @Test
        @DisplayName("Applies each nested record's own type rules")
        void nestedRecordsUseTheirOwnRecordTypeRules() {
            Map<String, Object> list = record("list", "list");
            Map<String, Object> root = record("entity", "root");
            root.put("_parents", new ArrayList<>(Arrays.asList(list)));

            ForbiddenFieldsLibrary library = new ForbiddenFieldsLibrary();
            RecordTypeRules entityRules = new RecordTypeRules();
            entityRules.setDefaultFields(new ArrayList<>(Arrays.asList("secret")));
            library.addRecordTypeRule("entities", entityRules);
            RecordTypeRules listRules = new RecordTypeRules();
            listRules.setDefaultFields(new ArrayList<>(Arrays.asList("_name")));
            library.addRecordTypeRule("lists", listRules);

            fieldFilterService.filterPayload(root, library, Arrays.asList("_parents"));

            Map<String, Object> filteredList = list(root.get("_parents")).get(0);
            assertThat(root).doesNotContainKey("secret").containsKey("_name");
            assertThat(filteredList).doesNotContainKey("_name").containsKey("secret");
        }

        @Test
        @DisplayName("Leaves nested user data without _recordType untouched")
        void plainNestedDataIsNotTouched() {
            Map<String, Object> address = new LinkedHashMap<>();
            address.put("secret", "keep-me");
            Map<String, Object> root = record("entity", "root");
            root.put("address", address);

            fieldFilterService.filterPayload(root, libraryForbidding("secret"), Collections.emptyList());

            assertThat(root).doesNotContainKey("secret");
            assertThat(address).containsEntry("secret", "keep-me");
        }

        @Test
        @DisplayName("Cleans a typed record nested under a typeless wrapper")
        void typedRecordUnderTypelessWrapperIsCleaned() {
            Map<String, Object> hidden = record("entity", "hidden");
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("items", new ArrayList<>(Arrays.asList(hidden)));
            Map<String, Object> root = record("entity", "root");
            root.put("wrapper", wrapper);

            fieldFilterService.filterPayload(root, libraryForbidding("secret"), Collections.emptyList());

            assertThat(hidden).doesNotContainKey("secret");
        }

        @Test
        @DisplayName("Removes a nested lookup filtered by a forbidden field")
        void nestedLookupFilteredByForbiddenFieldIsRemoved() {
            Map<String, Object> grandchild = record("entity", "grandchild");
            Map<String, Object> child = record("entity", "child");
            child.put("_children", new ArrayList<>(Arrays.asList(grandchild)));
            Map<String, Object> root = record("entity", "root");
            root.put("_children", new ArrayList<>(Arrays.asList(child)));

            Map<String, Set<String>> constraints = new HashMap<>();
            constraints.put("_children._children", new HashSet<>(Arrays.asList("secret")));

            fieldFilterService.filterPayload(root, libraryForbidding("_recordType", "secret"),
                    Arrays.asList("_children"), constraints);

            Map<String, Object> filteredChild = list(root.get("_children")).get(0);
            assertThat(filteredChild).doesNotContainKey("_children");
            assertThat(root).containsKey("_children");
        }

        @Test
        @DisplayName("Keeps a nested lookup filtered only by allowed fields")
        void nestedLookupFilteredByAllowedFieldIsKept() {
            Map<String, Object> grandchild = record("entity", "grandchild");
            Map<String, Object> child = record("entity", "child");
            child.put("_children", new ArrayList<>(Arrays.asList(grandchild)));
            Map<String, Object> root = record("entity", "root");
            root.put("_children", new ArrayList<>(Arrays.asList(child)));

            Map<String, Set<String>> constraints = new HashMap<>();
            constraints.put("_children._children", new HashSet<>(Arrays.asList("_name")));

            fieldFilterService.filterPayload(root, libraryForbidding("_recordType", "secret"),
                    Arrays.asList("_children"), constraints);

            Map<String, Object> filteredChild = list(root.get("_children")).get(0);
            assertThat(filteredChild).containsKey("_children");
        }

        @Test
        @DisplayName("A top-level constraint does not remove a nested lookup of the same name")
        void topLevelConstraintDoesNotAffectNestedLookupWithSameName() {
            Map<String, Object> grandchild = record("entity", "grandchild");
            Map<String, Object> child = record("entity", "child");
            child.put("_children", new ArrayList<>(Arrays.asList(grandchild)));
            Map<String, Object> root = record("entity", "root");
            root.put("_children", new ArrayList<>(Arrays.asList(child)));

            Map<String, Set<String>> constraints = new HashMap<>();
            constraints.put("_children", new HashSet<>(Arrays.asList("_name")));

            fieldFilterService.filterPayload(root, libraryForbidding("secret"),
                    Arrays.asList("_children"), constraints);

            assertThat(root).containsKey("_children");
            assertThat(list(root.get("_children")).get(0)).containsKey("_children");
        }
    }

    // ==================== Helper Methods ====================

    private Map<String, Object> createTestEntity() {
        Map<String, Object> entity = new HashMap<>();
        entity.put("id", UUID.randomUUID().toString());
        entity.put("name", "Test Entity");
        entity.put("kind", "generic-entity");
        entity.put("description", "A test entity");
        entity.put("_recordType", "entities");
        return entity;
    }

    /**
     * Creates a ForbiddenFieldsLibrary with default fields for a record type.
     */
    private ForbiddenFieldsLibrary createLibraryWithForbiddenFields(
            String recordType, String kind, List<String> forbiddenFields) {
        ForbiddenFieldsLibrary library = new ForbiddenFieldsLibrary();
        
        RecordTypeRules rules = new RecordTypeRules();
        
        if (kind == null) {
            // Set as default fields
            rules.setDefaultFields(new ArrayList<>(forbiddenFields));
        } else {
            // Set as kind-specific fields
            Map<String, List<String>> kinds = new HashMap<>();
            kinds.put(kind, new ArrayList<>(forbiddenFields));
            rules.setKinds(kinds);
        }
        
        library.addRecordTypeRule(recordType, rules);
        
        return library;
    }

    /**
     * Creates a ForbiddenFieldsLibrary with kind-specific forbidden fields.
     */
    private ForbiddenFieldsLibrary createLibraryWithKindSpecificFields(
            String recordType, String kind, List<String> forbiddenFields) {
        ForbiddenFieldsLibrary library = new ForbiddenFieldsLibrary();
        
        RecordTypeRules rules = new RecordTypeRules();
        rules.setDefaultFields(new ArrayList<>()); // Empty default
        
        Map<String, List<String>> kinds = new HashMap<>();
        kinds.put(kind, new ArrayList<>(forbiddenFields));
        rules.setKinds(kinds);
        
        library.addRecordTypeRule(recordType, rules);
        
        return library;
    }
}
