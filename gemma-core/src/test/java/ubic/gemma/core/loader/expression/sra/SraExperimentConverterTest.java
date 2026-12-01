package ubic.gemma.core.loader.expression.sra;

import org.junit.jupiter.api.Test;
import ubic.gemma.core.loader.expression.simple.model.SimpleCharacteristic;
import ubic.gemma.core.loader.expression.simple.model.SimpleExpressionExperimentMetadata;
import ubic.gemma.core.loader.expression.simple.model.SimpleSampleMetadata;
import ubic.gemma.core.loader.expression.sra.model.SraExperimentPackageSet;
import ubic.gemma.model.common.description.ExternalDatabases;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class SraExperimentConverterTest {

    @Test
    public void testOneSamplePerBioSample() throws IOException {
        SimpleExpressionExperimentMetadata metadata = new SraExperimentConverter()
                .convert( "PRJNA000001", parse(), null, null );
        assertThat( metadata.getShortName() ).isEqualTo( "PRJNA000001" );
        assertThat( metadata.getName() ).isEqualTo( "A test study" );
        assertThat( metadata.getDescription() ).isEqualTo( "Two brains." );
        assertThat( metadata.getAccession().getAccession() ).isEqualTo( "PRJNA000001" );
        assertThat( metadata.getAccession().getExternalDatabaseName() ).isEqualTo( ExternalDatabases.BIOPROJECT );
        assertThat( metadata.getTaxon().getNcbiId() ).isEqualTo( 9606 );
        assertThat( metadata.getArrayDesigns() ).singleElement()
                .satisfies( p -> assertThat( p.getShortName() ).isEqualTo( "Generic_human_ncbiIds" ) );

        // the genomic library is left out
        List<SimpleSampleMetadata> samples = new ArrayList<>( metadata.getSamples() );
        assertThat( samples ).extracting( SimpleSampleMetadata::getName ).containsExactly( "D1_BA9", "D2_BA9" );
        SimpleSampleMetadata first = samples.get( 0 );
        assertThat( first.getAccession().getAccession() ).isEqualTo( "SAMN1" );
        assertThat( first.getAccession().getExternalDatabaseName() ).isEqualTo( ExternalDatabases.BIOSAMPLE );
        assertThat( first.getDescription() ).contains( "SRX1 (SRR1); SRX2 (SRR2)" );
        assertThat( first.getCharacteristics() ).containsExactlyInAnyOrder(
                new SimpleCharacteristic( "sex", null, "female", null ),
                new SimpleCharacteristic( "collection_date", null, "missing", null ) );
        assertThat( first.getPairedReads() ).isTrue();
        assertThat( first.getLibraryStrategy() ).isEqualTo( "RNA-Seq" );
        // the two libraries differ
        assertThat( first.getLibrarySelection() ).isNull();
        assertThat( samples.get( 1 ).getLibrarySelection() ).isEqualTo( "Oligo-dT" );
    }

    @Test
    public void testRejectsAnotherBioProject() {
        assertThatThrownBy( () -> new SraExperimentConverter().convert( "PRJNA2", parse(), null, null ) )
                .isInstanceOf( IllegalArgumentException.class )
                .hasMessageContaining( "belongs to BioProject PRJNA000001" );
    }

    @Test
    public void testRejectsAStudySubmittedByGeo() throws IOException {
        SraExperimentPackageSet packages = parse();
        packages.getExperimentPackages().iterator().next().getStudy().setAlias( "GSE1" );
        assertThatThrownBy( () -> new SraExperimentConverter().convert( "PRJNA000001", packages, null, null ) )
                .isInstanceOf( IllegalArgumentException.class )
                .hasMessageContaining( "load the GEO series" );
    }

    private SraExperimentPackageSet parse() throws IOException {
        try ( InputStream in = Objects.requireNonNull( getClass().getResourceAsStream( "/data/loader/expression/sra/bioproject-test.xml" ) ) ) {
            return new SraXmlParser().parse( in );
        }
    }
}
