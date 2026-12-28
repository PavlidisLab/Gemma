package ubic.gemma.apps;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.context.support.WithSecurityContextTestExecutionListener;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestExecutionListeners;
import ubic.gemma.cli.util.EntityLocator;
import ubic.gemma.cli.util.test.BaseCliTest5;
import ubic.gemma.core.context.TestComponent;
import ubic.gemma.core.search.SearchService;
import ubic.gemma.core.util.GemmaRestApiClient;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditEventService;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditTrailService;
import ubic.gemma.persistence.service.expression.arrayDesign.ArrayDesignService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentSetService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentSubSetService;
import ubic.gemma.core.analysis.expression.diff.DifferentialExpressionAnalyzerService;
import ubic.gemma.model.analysis.expression.diff.DifferentialExpressionAnalysis;
import ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet;
import ubic.gemma.persistence.util.EntityUrlBuilder;

import java.util.Arrays;
import java.util.Collections;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static ubic.gemma.cli.util.test.Assertions.assertThat;

/**
 * {@code deleteSubSets} only lists or reports unless both {@code -subsetIds} and {@code -commit} are given.
 */
@WithMockUser
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ContextConfiguration
@TestExecutionListeners(value = WithSecurityContextTestExecutionListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
public class SubSetDeleterCliTest extends BaseCliTest5 {

    @Configuration
    @TestComponent
    static class SubSetDeleterCliTestContextConfiguration {

        @Bean
        @Scope("prototype")
        public SubSetDeleterCli subSetDeleterCli() {
            return new SubSetDeleterCli();
        }

        @Bean
        public ExpressionExperimentSubSetService expressionExperimentSubSetService() {
            return mock();
        }

        @Bean
        public DifferentialExpressionAnalyzerService differentialExpressionAnalyzerService() {
            return mock();
        }

        @Bean
        public ExpressionExperimentService eeService() {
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
        public ArrayDesignService arrayDesignService() {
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
    private SubSetDeleterCli cli;

    @Autowired
    private ExpressionExperimentService eeService;

    @Autowired
    private ExpressionExperimentSubSetService subSetService;

    @Autowired
    private DifferentialExpressionAnalyzerService analyzerService;

    @Autowired
    private EntityLocator entityLocator;

    private ExpressionExperiment ee;
    private ExpressionExperimentSubSet subset;
    private DifferentialExpressionAnalysis analysis;

    @BeforeEach
    public void setUp() {
        ee = new ExpressionExperiment();
        ee.setId( 1L );
        ee.setShortName( "GSE1" );
        subset = new ExpressionExperimentSubSet();
        subset.setId( 10L );
        subset.setName( "GSE1 - neuron" );
        analysis = new DifferentialExpressionAnalysis();
        analysis.setId( 100L );
        analysis.setExperimentAnalyzed( subset );
        when( entityLocator.locateExpressionExperiment( eq( "GSE1" ), anyBoolean() ) ).thenReturn( ee );
        when( eeService.getSubSetsWithBioAssays( ee ) ).thenReturn( Collections.singletonList( subset ) );
        when( subSetService.loadWithBioAssays( 10L ) ).thenReturn( subset );
        when( analyzerService.getAnalyses( ee ) ).thenReturn( Collections.singletonList( analysis ) );
    }

    @Test
    public void testListingDeletesNothing() {
        assertThat( cli )
                .withArguments( "-e", "GSE1" )
                .succeeds();
        verify( subSetService, never() ).remove( any( ExpressionExperimentSubSet.class ) );
    }

    @Test
    public void testWithoutCommitNothingIsDeleted() {
        assertThat( cli )
                .withArguments( "-e", "GSE1", "-subsetIds", "10" )
                .succeeds();
        verify( subSetService, never() ).remove( any( ExpressionExperimentSubSet.class ) );
        verify( analyzerService, never() ).deleteAnalyses( any(), anyCollection() );
    }

    @Test
    public void testCommitDeletesAnalysesThenSubSet() {
        assertThat( cli )
                .withArguments( "-e", "GSE1", "-subsetIds", "10", "-commit" )
                .succeeds();
        InOrder order = inOrder( analyzerService, subSetService );
        order.verify( analyzerService ).deleteAnalyses( ee, Collections.singletonList( analysis ) );
        order.verify( subSetService ).remove( subset );
    }

    @Test
    public void testUnknownSubSetDeletesNothing() {
        assertThat( cli )
                .withArguments( "-e", "GSE1", "-subsetIds", "10,11", "-commit" )
                .fails();
        verify( subSetService, never() ).remove( any( ExpressionExperimentSubSet.class ) );
    }

    @Test
    public void testCommitRequiresIds() {
        assertThat( cli )
                .withArguments( "-e", "GSE1", "-commit" )
                .fails();
        verify( subSetService, never() ).remove( any( ExpressionExperimentSubSet.class ) );
    }
}
