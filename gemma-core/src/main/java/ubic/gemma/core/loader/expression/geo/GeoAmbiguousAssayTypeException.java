package ubic.gemma.core.loader.expression.geo;

/**
 * Thrown when a series would be split by assay type but a sample's assay type rests on a keyword match alone.
 */
public class GeoAmbiguousAssayTypeException extends RuntimeException {

    public GeoAmbiguousAssayTypeException( String message ) {
        super( message );
    }
}
