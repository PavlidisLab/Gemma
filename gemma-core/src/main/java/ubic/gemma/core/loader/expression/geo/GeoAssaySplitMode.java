package ubic.gemma.core.loader.expression.geo;

/**
 * How a GEO series that holds both bulk and single-cell RNA-seq samples is imported.
 */
public enum GeoAssaySplitMode {
    /**
     * Split by assay type when every single-cell sample is declared as such by its library source or strategy; refuse
     * the import when a sample is single-cell only by a keyword match on its text or supplementary files.
     */
    AUTO,
    /**
     * Split by assay type and accept keyword matches as single-cell.
     */
    FORCE,
    /**
     * Never split by assay type.
     */
    OFF
}
