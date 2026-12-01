package ubic.gemma.core.loader.expression.sra;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ubic.gemma.core.loader.expression.simple.model.SimpleExpressionExperimentMetadata;
import ubic.gemma.core.util.test.BaseSpringContextTest5;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class SraExperimentLoaderServiceTest extends BaseSpringContextTest5 {

    @Autowired
    private SraExperimentLoaderService sraExperimentLoaderService;

    @Autowired
    private ExpressionExperimentService expressionExperimentService;

    private ExpressionExperiment ee;

    @AfterEach
    public void tearDown() {
        if ( ee != null ) {
            expressionExperimentService.remove( ee );
        }
    }

    @Test
    public void testLoad() throws IOException {
        ArrayDesign platform = this.getTestPersistentArrayDesign( 2, true );
        SimpleExpressionExperimentMetadata metadata;
        try ( InputStream in = Objects.requireNonNull( getClass().getResourceAsStream( "/data/loader/expression/sra/bioproject-test.xml" ) ) ) {
            metadata = new SraExperimentConverter()
                    .convert( "PRJNA000001", new SraXmlParser().parse( in ), null, platform.getShortName() );
        }

        ee = sraExperimentLoaderService.load( metadata, null );

        ee = expressionExperimentService.thaw( ee );
        assertThat( ee.getAccession() ).isNotNull();
        assertThat( ee.getAccession().getAccession() ).isEqualTo( "PRJNA000001" );
        assertThat( ee.getAccession().getExternalDatabase().getName() ).isEqualTo( "BioProject" );
        assertThat( ee.getSource() ).isEqualTo( "NCBI SRA" );
        assertThat( ee.getBioAssays() ).hasSize( 2 ).allSatisfy( ba -> {
            assertThat( ba.getAccession().getExternalDatabase().getName() ).isEqualTo( "BioSample" );
            assertThat( ba.getSequencePairedReads() ).isTrue();
        } );
        assertThat( ee.getCharacteristics() ).extracting( Characteristic::getValue ).contains( "bulk RNA-seq assay" );

        assertThatThrownBy( () -> sraExperimentLoaderService.load( metadata, null ) )
                .isInstanceOf( IllegalArgumentException.class )
                .hasMessageContaining( "already an experiment" );
        metadata.setShortName( "other" );
        assertThatThrownBy( () -> sraExperimentLoaderService.load( metadata, null ) )
                .isInstanceOf( IllegalArgumentException.class )
                .hasMessageContaining( "already an experiment for PRJNA000001" );
    }
}
