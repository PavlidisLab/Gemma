package ubic.gemma.core.loader.expression.sra;

import org.springframework.lang.Nullable;
import ubic.gemma.core.loader.expression.simple.model.SimpleExpressionExperimentMetadata;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

/**
 * Creates experiments for bulk RNA-seq studies that are in SRA but not in GEO. No data is loaded.
 */
public interface SraExperimentLoaderService {

    /**
     * Create the experiment described by {@link SraExperimentConverter#convert}.
     *
     * @param metadata the experiment
     * @param pubMedId primary publication, if any
     * @throws IllegalArgumentException if the short name, BioProject or any BioSample is already in Gemma
     */
    ExpressionExperiment load( SimpleExpressionExperimentMetadata metadata, @Nullable String pubMedId );
}
