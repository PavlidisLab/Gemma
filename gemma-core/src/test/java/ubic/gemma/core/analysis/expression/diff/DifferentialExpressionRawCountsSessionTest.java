package ubic.gemma.core.analysis.expression.diff;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import ubic.gemma.core.util.test.BaseSpringContextTest5;
import ubic.gemma.model.common.quantitationtype.*;
import ubic.gemma.model.expression.bioAssayData.RawExpressionDataVector;
import ubic.gemma.core.datastructure.matrix.ExpressionDataDoubleMatrix;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The raw counts used by the minimum variance filter are loaded and then read with no transaction open, and are matched
 * against design elements and samples loaded separately. This is not {@code @Transactional}, as in a real analysis.
 */
public class DifferentialExpressionRawCountsSessionTest extends BaseSpringContextTest5 {

    @Autowired
    private AnalysisSelectionAndExecutionService analysisSelectionAndExecutionService;

    @Autowired
    private ExpressionExperimentService expressionExperimentService;

    @Test
    public void testRawCountsCanBeReadOutsideOfATransaction() {
        ExpressionExperiment ee = createExperiment();
        QuantitationType existingQt = expressionExperimentService.getQuantitationTypes( ee ).iterator().next();
        Collection<RawExpressionDataVector> existing = expressionExperimentService.getRawDataVectors( ee, existingQt );
        // the vectors of one of the two platforms
        Long dimensionId = existing.iterator().next().getBioAssayDimension().getId();
        existing.removeIf( v -> !v.getBioAssayDimension().getId().equals( dimensionId ) );
        addCounts( ee, existing );

        // loaded independently of the counts
        Collection<RawExpressionDataVector> reloaded = expressionExperimentService.getRawDataVectors( ee, existingQt );
        reloaded.removeIf( v -> !v.getBioAssayDimension().getId().equals( dimensionId ) );
        ExpressionDataDoubleMatrix other = new ExpressionDataDoubleMatrix( ee, reloaded );

        ExpressionDataDoubleMatrix loaded = loadRawCounts( ee );

        assertThat( loaded ).isNotNull();
        assertThat( other.getDesignElements() ).isNotEmpty()
                .allSatisfy( de -> assertThat( loaded.getRowIndex( de ) ).isNotNegative() );
        assertThat( other.getMatrix().getColNames() ).isNotEmpty()
                .allSatisfy( bm -> assertThat( loaded.getColumnIndex( bm ) ).isNotNegative() );
        assertThat( loaded.getAsDouble( 0, 0 ) ).isEqualTo( 100 );
    }

    private ExpressionExperiment createExperiment() {
        return expressionExperimentService.thawLite( testHelper.getTestExpressionExperimentWithAllDependencies( false ) );
    }

    private ExpressionDataDoubleMatrix loadRawCounts( ExpressionExperiment ee ) {
        return ReflectionTestUtils.invokeMethod( analysisSelectionAndExecutionService, "loadRawCounts", ee );
    }

    private void addCounts( ExpressionExperiment ee, Collection<RawExpressionDataVector> templates ) {
        QuantitationType countQt = QuantitationType.Factory.newInstance();
        countQt.setName( "Counts" );
        countQt.setGeneralType( GeneralType.QUANTITATIVE );
        countQt.setType( StandardQuantitationType.COUNT );
        countQt.setScale( ScaleType.COUNT );
        countQt.setRepresentation( PrimitiveType.DOUBLE );
        List<RawExpressionDataVector> counts = new ArrayList<>();
        for ( RawExpressionDataVector v : templates ) {
            RawExpressionDataVector c = RawExpressionDataVector.Factory.newInstance();
            c.setExpressionExperiment( ee );
            c.setDesignElement( v.getDesignElement() );
            c.setBioAssayDimension( v.getBioAssayDimension() );
            c.setQuantitationType( countQt );
            double[] data = new double[v.getBioAssayDimension().getBioAssays().size()];
            Arrays.fill( data, 100 );
            c.setDataAsDoubles( data );
            counts.add( c );
        }
        expressionExperimentService.addRawDataVectors( ee, countQt, counts );
    }
}
