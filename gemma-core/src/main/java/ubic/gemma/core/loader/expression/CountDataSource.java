package ubic.gemma.core.loader.expression;

import lombok.Value;

import javax.annotation.Nullable;

/**
 * Where count data came from, when it was not produced by our own pipeline. The label is appended to the names of the
 * quantitation types made from the data, so that it is visible wherever the data is.
 */
@Value
public class CountDataSource {

    /**
     * Short label, such as a resource and release.
     */
    String label;

    /**
     * Longer account of the source, such as the file, its date and the citation.
     */
    @Nullable
    String description;
}
