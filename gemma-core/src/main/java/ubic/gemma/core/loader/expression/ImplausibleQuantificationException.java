package ubic.gemma.core.loader.expression;

import java.util.List;

/**
 * Raised before any data is replaced when {@link QuantificationGate} finds the new counts implausible.
 */
public class ImplausibleQuantificationException extends IllegalArgumentException {

    private final List<String> problems;

    public ImplausibleQuantificationException( String shortName, List<String> problems ) {
        super( shortName + ": the new counts look implausible and nothing was changed:\n - " + String.join( "\n - ", problems ) );
        this.problems = problems;
    }

    public List<String> getProblems() {
        return problems;
    }
}
