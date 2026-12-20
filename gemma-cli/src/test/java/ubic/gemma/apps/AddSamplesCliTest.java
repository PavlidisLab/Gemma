package ubic.gemma.apps;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.context.support.WithSecurityContextTestExecutionListener;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestExecutionListeners;
import ubic.gemma.cli.util.EntityLocator;
import ubic.gemma.cli.util.test.BaseCliTest5;
import ubic.gemma.core.context.TestComponent;
import ubic.gemma.core.search.SearchService;
import ubic.gemma.core.util.GemmaRestApiClient;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.genome.Taxon;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditEventService;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditTrailService;
import ubic.gemma.persistence.service.expression.biomaterial.BioMaterialService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentSetService;
import ubic.gemma.persistence.util.EntityUrlBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;

import static ubic.gemma.cli.util.test.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Runs addSamples through its real option parsing (a clashing option letter fails at startup).
 */
@ContextConfiguration
@TestExecutionListeners(value = WithSecurityContextTestExecutionListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
public class AddSamplesCliTest extends BaseCliTest5 {

    @Configuration
    @TestComponent
    static class CC {
        @Bean
        public AddSamplesCli addSamplesCli() {
            return new AddSamplesCli();
        }

        @Bean
        public ExpressionExperimentService eeService() {
            return mock();
        }

        @Bean
        public BioMaterialService bioMaterialService() {
            return mock();
        }

        @Bean
        public ubic.gemma.persistence.service.expression.arrayDesign.ArrayDesignService arrayDesignService() {
            return mock();
        }

        @Bean
        public ExpressionExperimentSetService expressionExperimentSetService() {
            return mock();
        }

        @Bean
        public SearchService searchService() {
            return mock();
        }

        @Bean
        public AuditTrailService auditTrailService() {
            return mock();
        }

        @Bean
        public AuditEventService auditEventService() {
            return mock();
        }

        @Bean
        public EntityLocator entityLocator() {
            return mock();
        }

        @Bean
        public EntityUrlBuilder entityUrlBuilder() {
            return new EntityUrlBuilder( "http://localhost:8080" );
        }

        @Bean
        public GemmaRestApiClient gemmaRestApiClient() {
            return mock();
        }
    }

    @Autowired
    private AddSamplesCli cli;
    @Autowired
    private ExpressionExperimentService eeService;
    @Autowired
    private BioMaterialService bioMaterialService;
    @Autowired
    private EntityLocator entityLocator;

    @BeforeEach
    void resetMocks() {
        reset( eeService, bioMaterialService, entityLocator );
    }

    @Test
    @WithMockUser
    void addsASampleWithItsCharacteristics( @TempDir Path dir ) throws Exception {
        Path file = dir.resolve( "samples.tsv" );
        Files.write( file, java.util.Arrays.asList( "sample\tcenter\tSex", "new1\tUPMC\tF" ) );

        ExpressionExperiment ee = new ExpressionExperiment();
        ee.setId( 1L );
        ee.setShortName( "GSE1" );
        BioAssay existing = BioAssay.Factory.newInstance();
        existing.setId( 5L );
        existing.setName( "old1" );
        BioMaterial oldBm = BioMaterial.Factory.newInstance();
        oldBm.setName( "old1" );
        oldBm.setSourceTaxon( new Taxon() );
        existing.setSampleUsed( oldBm );
        ee.setBioAssays( new HashSet<>( Collections.singletonList( existing ) ) );
        when( entityLocator.locateExpressionExperiment( eq( "GSE1" ), anyBoolean() ) ).thenReturn( ee );
        when( eeService.thaw( any() ) ).thenReturn( ee );
        when( bioMaterialService.create( any( BioMaterial.class ) ) ).thenAnswer( i -> i.getArgument( 0 ) );

        org.mockito.ArgumentCaptor<BioMaterial> bm = org.mockito.ArgumentCaptor.forClass( BioMaterial.class );
        assertThat( cli ).withArguments( "-e", "GSE1", "-samplesFile", file.toString() ).succeeds();

        verify( bioMaterialService ).create( bm.capture() );
        org.assertj.core.api.Assertions.assertThat( bm.getValue().getName() ).isEqualTo( "new1" );
        org.assertj.core.api.Assertions.assertThat( bm.getValue().getCharacteristics() ).extracting( Characteristic::getCategory ).containsExactlyInAnyOrder( "center", "Sex" );
        org.assertj.core.api.Assertions.assertThat( ee.getBioAssays() ).hasSize( 2 );
        verify( eeService ).update( ee );
    }
}
