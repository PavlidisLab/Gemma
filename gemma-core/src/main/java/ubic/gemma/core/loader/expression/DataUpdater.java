package ubic.gemma.core.loader.expression;

import ubic.gemma.core.util.matrix.DoubleMatrix;
import ubic.gemma.core.datastructure.matrix.ExpressionDataDoubleMatrix;
import ubic.gemma.core.loader.expression.sequencing.SequencingMetadata;
import ubic.gemma.model.common.quantitationtype.QuantitationType;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

import org.springframework.lang.Nullable;
import java.io.IOException;
import java.util.Map;

public interface DataUpdater {
    void addAffyDataFromAPTOutput( ExpressionExperiment ee, String pathToAptOutputFile ) throws IOException;

    void addCountData( ExpressionExperiment ee, ArrayDesign targetArrayDesign,
            @Nullable DoubleMatrix<String, String> countMatrix, @Nullable DoubleMatrix<String, String> rpkmMatrix,
            Map<BioAssay, SequencingMetadata> sequencingMetadata, boolean allowMissingSamples );

    /**
     * Same as {@link #addCountData(ExpressionExperiment, ArrayDesign, DoubleMatrix, DoubleMatrix, Map, boolean)}, but
     * lets the caller override {@link QuantificationGate}.
     *
     * @param force add the data even if {@link QuantificationGate} finds the counts implausible
     * @throws ImplausibleQuantificationException before anything is changed, if the counts fail the gate and
     *                                            {@code force} is false
     */
    void addCountData( ExpressionExperiment ee, ArrayDesign targetArrayDesign,
            @Nullable DoubleMatrix<String, String> countMatrix, @Nullable DoubleMatrix<String, String> rpkmMatrix,
            Map<BioAssay, SequencingMetadata> sequencingMetadata, boolean allowMissingSamples, boolean force );

    /**
     * As {@code addCountData} with {@code force}, recording where the data came from on the quantitation types.
     *
     * @param source source of the data, or null if it was produced by our own pipeline
     */
    void addCountData( ExpressionExperiment ee, ArrayDesign targetArrayDesign, DoubleMatrix<String, String> countMatrix,
            DoubleMatrix<String, String> rpkmMatrix, Map<BioAssay, SequencingMetadata> sequencingMetadata,
            boolean allowMissingSamples, boolean force, @Nullable CountDataSource source );

    void log2cpmFromCounts( ExpressionExperiment ee, QuantitationType qt );

    void replaceData( ExpressionExperiment ee, ArrayDesign targetPlatform, QuantitationType qt,
            DoubleMatrix<String, String> data );

    void reprocessAffyDataFromCel( ExpressionExperiment ee );

    void addData( ExpressionExperiment ee, ArrayDesign targetPlatform, ExpressionDataDoubleMatrix data );

    void replaceData( ExpressionExperiment ee, ArrayDesign targetPlatform,
            ExpressionDataDoubleMatrix data );
}
