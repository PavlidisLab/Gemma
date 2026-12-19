package ubic.gemma.model.common.description;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "disease" is a category under two URIs while annotations move from EFO's retired term to MONDO's, and a subject
 * under either is a disease.
 */
class RelationTopicalityDiseaseCategoryTest {

    private static final String EFO_DISEASE = "http://www.ebi.ac.uk/efo/EFO_0000408";
    private static final String MONDO_DISEASE = "http://purl.obolibrary.org/obo/MONDO_0000001";

    @Test
    void aSubjectIsADiseaseUnderEitherCategoryUri() {
        assertThat( RelationTopicality.subjectIsADisease( EFO_DISEASE, null ) ).isTrue();
        assertThat( RelationTopicality.subjectIsADisease( MONDO_DISEASE, null ) ).isTrue();
    }
}
