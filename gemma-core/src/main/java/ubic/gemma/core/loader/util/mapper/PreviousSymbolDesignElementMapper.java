package ubic.gemma.core.loader.util.mapper;

import lombok.Getter;
import ubic.gemma.model.expression.designElement.CompositeSequence;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Resolves identifiers that are previous symbols of a gene. Which identifiers, and to what, is settled when the mapper
 * is made, because it depends on what the other identifiers of the same file resolve to.
 */
public class PreviousSymbolDesignElementMapper implements DesignElementMapper {

    private final Map<String, CompositeSequence> mapping;

    /**
     * Previous symbol to the current symbol it was read as.
     */
    @Getter
    private final SortedMap<String, String> renames;

    private PreviousSymbolDesignElementMapper( Map<String, CompositeSequence> mapping, SortedMap<String, String> renames ) {
        this.mapping = mapping;
        this.renames = renames;
    }

    /**
     * An identifier is read as a previous symbol only when none of the other mappers can resolve it, the current symbol
     * matches one element, no other identifier resolves to that element, and no other previous symbol leads there.
     *
     * @param previousToCurrent previous symbol to current symbol, see {@link HgncPreviousSymbols}
     * @param mappers           the mappers applied first, which include an {@link OfficialSymbolDesignElementMapper}
     */
    public static PreviousSymbolDesignElementMapper create( Map<String, String> previousToCurrent,
            List<DesignElementMapper> mappers, Collection<CompositeSequence> candidates, Collection<String> identifiers ) {
        GeneIdentifierMappingReport others = new GeneIdentifierMappingReport( mappers, candidates, identifiers );
        EntityMapper.StatefulEntityMapper<CompositeSequence> symbols = mappers.stream()
                .filter( m -> m instanceof OfficialSymbolDesignElementMapper )
                .findFirst()
                .orElseThrow( () -> new IllegalArgumentException( "An official symbol mapper is required." ) )
                .forCandidates( candidates );
        Set<CompositeSequence> claimed = new HashSet<>( others.getResolved().values() );
        Map<String, CompositeSequence> mapping = new HashMap<>();
        for ( String identifier : others.getUnmapped() ) {
            String current = previousToCurrent.get( identifier.trim() );
            if ( current != null ) {
                symbols.matchOne( current )
                        .filter( cs -> !claimed.contains( cs ) )
                        .ifPresent( cs -> mapping.put( identifier, cs ) );
            }
        }
        Map<CompositeSequence, Long> uses = mapping.values().stream()
                .collect( Collectors.groupingBy( cs -> cs, Collectors.counting() ) );
        mapping.values().removeIf( cs -> uses.get( cs ) > 1 );
        SortedMap<String, String> renames = new TreeMap<>();
        mapping.keySet().forEach( p -> renames.put( p, previousToCurrent.get( p.trim() ) ) );
        return new PreviousSymbolDesignElementMapper( mapping, renames );
    }

    @Override
    public String getName() {
        return "HGNC previous symbol";
    }

    @Override
    public EntityMapper.StatefulEntityMapper<CompositeSequence> forCandidates( Collection<CompositeSequence> candidates ) {
        Set<CompositeSequence> allowed = new HashSet<>( candidates );
        Map<String, CompositeSequence> scoped = new HashMap<>( mapping );
        scoped.values().retainAll( allowed );
        return new EntityMapper.StatefulEntityMapper<CompositeSequence>() {
            @Override
            public String getName() {
                return PreviousSymbolDesignElementMapper.this.getName();
            }

            @Override
            public boolean contains( String identifier ) {
                return scoped.containsKey( identifier );
            }

            @Override
            public boolean containsAny( Collection<String> identifiers ) {
                return identifiers.stream().anyMatch( scoped::containsKey );
            }

            @Override
            public Optional<CompositeSequence> matchOne( String identifier ) {
                return Optional.ofNullable( scoped.get( identifier ) );
            }

            @Override
            public Map<String, CompositeSequence> matchOne( Collection<String> identifiers ) {
                return identifiers.stream().filter( scoped::containsKey )
                        .collect( Collectors.toMap( i -> i, scoped::get, ( a, b ) -> a ) );
            }

            @Override
            public Set<CompositeSequence> matchAll( String identifier ) {
                return matchOne( identifier ).map( Collections::singleton ).orElse( Collections.emptySet() );
            }

            @Override
            public Map<String, Set<CompositeSequence>> matchAll( Collection<String> identifiers ) {
                return matchOne( identifiers ).entrySet().stream()
                        .collect( Collectors.toMap( Map.Entry::getKey, e -> Collections.singleton( e.getValue() ) ) );
            }

            @Override
            public MappingStatistics getMappingStatistics( Collection<String> identifiers ) {
                long n = identifiers.stream().filter( scoped::containsKey ).count();
                return new MappingStatistics( identifiers.isEmpty() ? 0 : ( double ) n / identifiers.size(),
                        scoped.isEmpty() ? 0 : ( double ) n / scoped.size() );
            }
        };
    }
}
