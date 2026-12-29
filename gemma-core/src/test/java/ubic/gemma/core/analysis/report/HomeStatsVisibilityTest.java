package ubic.gemma.core.analysis.report;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ubic.gemma.core.security.SecurityService;
import ubic.gemma.core.util.test.BaseSpringContextTest5;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The home page snapshot is served to anonymous visitors, so private experiments must not be counted in it.
 */
@Tag("integration")
public class HomeStatsVisibilityTest extends BaseSpringContextTest5 {

    @Autowired
    private HomeStatsService homeStatsService;

    @Autowired
    private SecurityService securityService;

    @Autowired
    private ExpressionExperimentService expressionExperimentService;

    private ExpressionExperiment ee;

    @AfterEach
    public void removeExperiment() {
        if ( ee != null ) {
            expressionExperimentService.remove( ee );
        }
    }

    @Test
    public void testSamplesOfPrivateExperimentsAreNotCounted() {
        HomeStats before = homeStatsService.refresh();

        ee = testHelper.getTestPersistentBasicExpressionExperiment();
        securityService.makePrivate( ee );
        HomeStats whilePrivate = homeStatsService.refresh();
        assertThat( whilePrivate.getSampleCount() ).isEqualTo( before.getSampleCount() );
        assertThat( whilePrivate.getSamplesByTech() ).isEqualTo( before.getSamplesByTech() );
        assertThat( whilePrivate.getFactorValuesByCategory() ).usingRecursiveComparison()
                .isEqualTo( before.getFactorValuesByCategory() );

        securityService.makePublic( ee );
        HomeStats whilePublic = homeStatsService.refresh();
        assertThat( whilePublic.getSampleCount() ).isGreaterThan( before.getSampleCount() );
    }
}
