package ubic.gemma.core.analysis.preprocess.batcheffects;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.experiment.ExperimentalDesign;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.expression.bioAssay.BioAssayService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * fillBatchInformation says whether batch information was recorded; singleton batches record none.
 */
class BatchInfoFillResultTest {

    @Test
    void singletonBatchesReportThatNothingWasRecorded( @TempDir Path dir ) throws Exception {
        Files.write( dir.resolve( "GSE1.fastq-headers-table.txt" ),
                Collections.singletonList( "s1\tSRR1\tGPL1\turl\t@SRR1.1" ) );

        ExpressionExperiment ee = new ExpressionExperiment();
        ee.setShortName( "GSE1" );
        ee.setExperimentalDesign( new ExperimentalDesign() );
        BioAssay ba = new BioAssay();
        ba.setName( "s1" );
        BioMaterial bm = new BioMaterial();
        bm.setName( "s1" );
        ba.setSampleUsed( bm );
        ee.setBioAssays( new HashSet<>( Collections.singletonList( ba ) ) );

        ExpressionExperimentService eeService = mock( ExpressionExperimentService.class );
        when( eeService.thawLite( any() ) ).thenReturn( ee );
        when( eeService.isRNASeq( any() ) ).thenReturn( true );
        BatchInfoPopulationHelperService helper = mock( BatchInfoPopulationHelperService.class );
        when( helper.createRnaSeqBatchFactor( any(), any() ) )
                .thenThrow( new SingletonBatchesException( ee, "Could not resolve singleton batches" ) );

        BatchInfoPopulationServiceImpl service = new BatchInfoPopulationServiceImpl();
        ReflectionTestUtils.setField( service, "expressionExperimentService", eeService );
        ReflectionTestUtils.setField( service, "batchInfoPopulationHelperService", helper );
        ReflectionTestUtils.setField( service, "bioAssayService", mock( BioAssayService.class ) );
        service.setFastqHeadersDir( dir );

        assertThat( service.fillBatchInformation( ee, true ) ).isFalse();
        Mockito.verify( helper ).createRnaSeqBatchFactor( any(), any() );
    }
}
