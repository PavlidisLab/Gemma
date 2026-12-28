package ubic.gemma.core.analysis.expression.diff;

import lombok.Getter;
import org.springframework.lang.Nullable;

/**
 * Base exception for all differential analysis-related exceptions.
 * @author poirigui
 */
@Getter
public class AnalysisException extends RuntimeException {

    private final DifferentialExpressionAnalysisConfig config;

    /**
     * How much data was left when the analysis failed, if it got as far as filtering.
     */
    @Nullable
    private String dataSummary;

    public AnalysisException( String message, DifferentialExpressionAnalysisConfig config ) {
        super( message );
        this.config = config;
    }

    public AnalysisException( DifferentialExpressionAnalysisConfig config, Throwable cause ) {
        super( cause );
        this.config = config;
    }

    void setDataSummary( String dataSummary ) {
        this.dataSummary = dataSummary;
    }
}
