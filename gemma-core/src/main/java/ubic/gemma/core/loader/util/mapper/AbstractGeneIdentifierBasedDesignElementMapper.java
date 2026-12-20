package ubic.gemma.core.loader.util.mapper;

import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.model.genome.Gene;

import org.springframework.lang.Nullable;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Base class for design element mapper that use gene identifiers.
 * @author poirigui
 */
public abstract class AbstractGeneIdentifierBasedDesignElementMapper<K> implements DesignElementMapper {

    private final Map<CompositeSequence, Set<Gene>> cs2g;

    protected AbstractGeneIdentifierBasedDesignElementMapper( Map<CompositeSequence, Set<Gene>> cs2g ) {
        this.cs2g = new HashMap<>( cs2g );
    }

    @Override
    public EntityMapper.StatefulEntityMapper<CompositeSequence> forCandidates( Collection<CompositeSequence> candidates ) {
        return new StatefulDesignElementMapper( candidates );
    }

    private class StatefulDesignElementMapper implements StatefulEntityMapper<CompositeSequence> {

        private final Map<K, CompositeSequence> elementsMapping;
        /** Identifiers that belong to more than one design element, when this mapper refuses them. */
        private final Set<K> ambiguous = new HashSet<>();

        private StatefulDesignElementMapper( Collection<CompositeSequence> designElements ) {
            Map<K, CompositeSequence> elementsMapping = new HashMap<>();
            for ( CompositeSequence cs : designElements ) {
                if ( !cs2g.containsKey( cs ) ) {
                    continue;
                }
                for ( Gene g : cs2g.get( cs ) ) {
                    K id = getIdentifier( g );
                    if ( id != null ) {
                        CompositeSequence previous = elementsMapping.putIfAbsent( id, cs );
                        if ( previous != null && !previous.equals( cs ) && refuseAmbiguousIdentifiers() ) {
                            ambiguous.add( id );
                        }
                    }
                }
            }
            elementsMapping.keySet().removeAll( ambiguous );
            this.elementsMapping = elementsMapping;
        }

        @Override
        public String getName() {
            return AbstractGeneIdentifierBasedDesignElementMapper.this.getName() + " for " + elementsMapping + " candidates";
        }

        @Override
        public boolean contains( String geneIdentifier ) {
            K id = processIdentifier( geneIdentifier );
            return id != null && elementsMapping.containsKey( id );
        }

        @Override
        public boolean isAmbiguous( String geneIdentifier ) {
            K id = processIdentifier( geneIdentifier );
            return id != null && ambiguous.contains( id );
        }

        @Override
        public boolean containsAny( Collection<String> geneIdentifiers ) {
            return geneIdentifiers.stream().anyMatch( this::contains );
        }

        @Override
        public Optional<CompositeSequence> matchOne( String geneIdentifier ) {
            K id = processIdentifier( geneIdentifier );
            if ( id == null ) {
                return Optional.empty();
            }
            return Optional.ofNullable( elementsMapping.get( id ) );
        }

        @Override
        public Map<String, CompositeSequence> matchOne( Collection<String> identifiers ) {
            Map<String, CompositeSequence> map = new HashMap<>();
            for ( String id : identifiers ) {
                K k = processIdentifier( id );
                if ( k != null && elementsMapping.containsKey( k ) ) {
                    map.put( id, elementsMapping.get( k ) );
                }
            }
            return map;
        }

        @Override
        public Set<CompositeSequence> matchAll( String geneIdentifier ) {
            K id = processIdentifier( geneIdentifier );
            if ( id == null ) {
                return Collections.emptySet();
            }
            CompositeSequence result = elementsMapping.get( id );
            return result != null ? Collections.singleton( result ) : Collections.emptySet();
        }

        @Override
        public Map<String, Set<CompositeSequence>> matchAll( Collection<String> identifiers ) {
            Map<String, Set<CompositeSequence>> map = new HashMap<>();
            for ( String id : identifiers ) {
                K k = processIdentifier( id );
                if ( k != null && elementsMapping.containsKey( k ) ) {
                    map.computeIfAbsent( id, ignored -> new HashSet<>() ).add( elementsMapping.get( k ) );
                }
            }
            return map;
        }

        @Override
        public MappingStatistics getMappingStatistics( Collection<String> identifiers ) {
            long overlap = identifiers.stream()
                    .map( AbstractGeneIdentifierBasedDesignElementMapper.this::processIdentifier )
                    .filter( Objects::nonNull )
                    .filter( elementsMapping::containsKey )
                    .count();
            Set<K> strippedGeneIdentifiers = identifiers.stream()
                    .map( AbstractGeneIdentifierBasedDesignElementMapper.this::processIdentifier )
                    .filter( Objects::nonNull )
                    .collect( Collectors.toSet() );
            long coverage = elementsMapping.keySet().stream()
                    .filter( strippedGeneIdentifiers::contains )
                    .count();
            return new MappingStatistics( ( double ) overlap / identifiers.size(), ( double ) coverage / elementsMapping.size() );
        }
    }

    @Override
    public String toString() {
        return getName();
    }

    /**
     * Whether an identifier shared by more than one design element is left unmapped, as opposed to going to the first
     * one found. Mappers for identifiers that are not unique by definition, such as symbols, should refuse them.
     */
    protected boolean refuseAmbiguousIdentifiers() {
        return false;
    }

    /**
     * Extract an identifier from the gene.
     */
    @Nullable
    protected abstract K getIdentifier( Gene gene );

    /**
     * Extract an identifier from an externally supplied string.
     * <p>
     * This may return null if the identifier cannot be parsed.
     */
    @Nullable
    protected abstract K processIdentifier( String identifier );
}
