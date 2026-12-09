package ubic.gemma.core.loader.util.mapper;

import lombok.Getter;
import ubic.gemma.model.expression.designElement.CompositeSequence;

import java.util.*;
import java.util.stream.Collectors;

/**
 * What became of each external gene identifier when it was resolved against a platform with an ordered list of
 * mappers, such as NCBI ID, then Ensembl ID, then symbol. An identifier is resolved by the first mapper that can, so
 * a symbol is only used when no ID matched.
 * <p>
 * The report exists so that a gene that is not stored is a number and a name in the log, not silence.
 * @author poirigui
 */
public class GeneIdentifierMappingReport {

    private final List<String> mapperNames = new ArrayList<>();
    private final Map<String, Integer> resolvedBy = new LinkedHashMap<>();
    @Getter
    private final Map<String, CompositeSequence> resolved = new LinkedHashMap<>();
    @Getter
    private final List<String> ambiguous = new ArrayList<>();
    @Getter
    private final List<String> unmapped = new ArrayList<>();
    private final int numberOfIdentifiers;
    private final int numberOfCandidates;

    /**
     * @param mappers    in order of precedence
     * @param candidates the design elements the identifiers are resolved against
     */
    public GeneIdentifierMappingReport( List<DesignElementMapper> mappers, Collection<CompositeSequence> candidates,
            Collection<String> identifiers ) {
        List<EntityMapper.StatefulEntityMapper<CompositeSequence>> stateful = new ArrayList<>();
        for ( DesignElementMapper mapper : mappers ) {
            mapperNames.add( mapper.getName() );
            resolvedBy.put( mapper.getName(), 0 );
            stateful.add( mapper.forCandidates( candidates ) );
        }
        this.numberOfIdentifiers = identifiers.size();
        this.numberOfCandidates = candidates.size();
        for ( String identifier : new TreeSet<>( identifiers ) ) {
            boolean found = false;
            boolean isAmbiguous = false;
            for ( int i = 0; i < stateful.size() && !found; i++ ) {
                Optional<CompositeSequence> cs = stateful.get( i ).matchOne( identifier );
                if ( cs.isPresent() ) {
                    resolved.put( identifier, cs.get() );
                    resolvedBy.merge( mapperNames.get( i ), 1, Integer::sum );
                    found = true;
                } else if ( stateful.get( i ).isAmbiguous( identifier ) ) {
                    isAmbiguous = true;
                }
            }
            if ( !found ) {
                ( isAmbiguous ? ambiguous : unmapped ).add( identifier );
            }
        }
    }

    /**
     * Proportion of the identifiers that were resolved.
     */
    public double getOverlap() {
        return numberOfIdentifiers == 0 ? 0 : ( double ) resolved.size() / numberOfIdentifiers;
    }

    /**
     * Proportion of the design elements that an identifier was resolved to.
     */
    public double getCoverage() {
        return numberOfCandidates == 0 ? 0 : ( double ) new HashSet<>( resolved.values() ).size() / numberOfCandidates;
    }

    public int getNumberOfResolved() {
        return resolved.size();
    }

    /**
     * One paragraph: how many identifiers each mapper resolved, and the ambiguous and unmapped ones by name.
     */
    public String summarize( int maxExamples ) {
        StringBuilder sb = new StringBuilder();
        sb.append( String.format( "%d of %d gene identifiers were resolved (%s). ", resolved.size(), numberOfIdentifiers,
                resolvedBy.entrySet().stream().map( e -> e.getValue() + " by " + e.getKey() ).collect( Collectors.joining( ", " ) ) ) );
        if ( !ambiguous.isEmpty() ) {
            sb.append( String.format( "%d are ambiguous, matching more than one platform element, and were not stored: %s. ",
                    ambiguous.size(), examples( ambiguous, maxExamples ) ) );
        }
        if ( !unmapped.isEmpty() ) {
            sb.append( String.format( "%d matched nothing and were not stored: %s. ", unmapped.size(), examples( unmapped, maxExamples ) ) );
        }
        return sb.toString().trim();
    }

    private static String examples( List<String> values, int max ) {
        String shown = values.stream().limit( max ).collect( Collectors.joining( ", " ) );
        return values.size() > max ? shown + ", ... (" + ( values.size() - max ) + " more)" : shown;
    }
}
