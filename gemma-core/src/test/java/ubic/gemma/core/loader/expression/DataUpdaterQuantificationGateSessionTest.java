package ubic.gemma.core.loader.expression;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import ubic.gemma.core.util.matrix.DenseDoubleMatrix;
import ubic.gemma.core.util.matrix.DoubleMatrix;
import ubic.gemma.core.util.test.BaseSpringContextTest5;
import ubic.gemma.model.common.quantitationtype.*;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.bioAssayData.BioAssayDimension;
import ubic.gemma.model.expression.bioAssayData.RawExpressionDataVector;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.expression.arrayDesign.ArrayDesignService;
import ubic.gemma.persistence.service.expression.bioAssayData.BioAssayDimensionService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.util.*;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The plausibility check of {@code addCountData} reads the counts that are about to be replaced. It runs with no
 * transaction open (the orchestrator is {@code Propagation.NEVER}), so the vectors must be loaded with what the matrix
 * needs: a lazy {@code BioAssayDimension} failed with a {@code LazyInitializationException} on every re-load of an
 * experiment that already had counts.
 * <p>
 * This is not {@code @Transactional}, as in a real load.
 */
public class DataUpdaterQuantificationGateSessionTest extends BaseSpringContextTest5 {

    @Autowired
    private DataUpdater dataUpdater;

    @Autowired
    private ExpressionExperimentService expressionExperimentService;

    @Autowired
    private ArrayDesignService arrayDesignService;

    @Autowired
    private BioAssayDimensionService bioAssayDimensionService;

    @Test
    public void testExistingCountsCanBeComparedWithNoTransactionOpen() {
        ArrayDesign ad = arrayDesignService.thaw( testHelper.getTestPersistentArrayDesign( 20, true, false ) );
        ExpressionExperiment ee = expressionExperimentService
                .thawLite( testHelper.getTestPersistentBasicExpressionExperiment( ad, false ) );
        BioAssayDimension dimension = BioAssayDimension.Factory.newInstance();
        dimension.setBioAssays( new ArrayList<>( ee.getBioAssays() ) );
        dimension = bioAssayDimensionService.findOrCreate( dimension );
        List<CompositeSequence> elements = new ArrayList<>( ad.getCompositeSequences() );
        addCounts( ee, elements, dimension );

        // a detached experiment, as the CLI hands it over
        ee = expressionExperimentService.thaw( ee );
        // the fixture gives each bioassay an accession equal to its name, which the sample lookup rejects
        for ( BioAssay ba : ee.getBioAssays() ) {
            ba.setAccession( null );
        }

        List<BioAssay> bioAssays = new ArrayList<>( dimension.getBioAssays() );
        List<BioMaterial> samples = bioAssays.stream().map( BioAssay::getSampleUsed ).collect( Collectors.toList() );

        double[][] counts = new double[elements.size()][samples.size()];
        for ( double[] row : counts ) {
            Arrays.fill( row, 100 );
        }
        DoubleMatrix<String, String> countMatrix = new DenseDoubleMatrix<>( counts );
        countMatrix.setRowNames( elements.stream().map( CompositeSequence::getName ).collect( Collectors.toList() ) );
        countMatrix.setColumnNames( samples.stream().map( BioMaterial::getName ).collect( Collectors.toList() ) );
        DoubleMatrix<CompositeSequence, BioMaterial> properCountMatrix = new DenseDoubleMatrix<>( counts );
        properCountMatrix.setRowNames( elements );
        properCountMatrix.setColumnNames( samples );

        Object target = AopTestUtils.getUltimateTargetObject( dataUpdater );
        Object problems = ReflectionTestUtils.invokeMethod( target, "checkQuantification", ee, countMatrix,
                properCountMatrix, Collections.emptyMap(), false );

        assertThat( problems ).isNull();
    }

    private void addCounts( ExpressionExperiment ee, List<CompositeSequence> elements, BioAssayDimension dimension ) {
        QuantitationType countQt = QuantitationType.Factory.newInstance();
        countQt.setName( "Counts" );
        countQt.setGeneralType( GeneralType.QUANTITATIVE );
        countQt.setType( StandardQuantitationType.COUNT );
        countQt.setScale( ScaleType.COUNT );
        countQt.setRepresentation( PrimitiveType.DOUBLE );
        List<RawExpressionDataVector> counts = new ArrayList<>();
        for ( CompositeSequence cs : elements ) {
            RawExpressionDataVector c = RawExpressionDataVector.Factory.newInstance();
            c.setExpressionExperiment( ee );
            c.setDesignElement( cs );
            c.setBioAssayDimension( dimension );
            c.setQuantitationType( countQt );
            double[] data = new double[dimension.getBioAssays().size()];
            Arrays.fill( data, 100 );
            c.setDataAsDoubles( data );
            counts.add( c );
        }
        expressionExperimentService.addRawDataVectors( ee, countQt, counts );
    }
}
