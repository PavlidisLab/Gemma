package ubic.gemma.core.loader.util.mapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.model.genome.Gene;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

/**
 * Identifiers are resolved by NCBI ID, then Ensembl ID, then symbol; a symbol shared by two elements is refused, and
 * every gene that is not stored is named.
 */
class GeneIdentifierMappingReportTest {

    private final Map<CompositeSequence, Set<Gene>> cs2g = new HashMap<>();
    private final List<CompositeSequence> platform = new ArrayList<>();

    private CompositeSequence element( long id, int ncbiId, String ensemblId, String symbol ) {
        CompositeSequence cs = new CompositeSequence();
        cs.setId( id );
        Gene g = new Gene();
        g.setNcbiGeneId( ncbiId );
        g.setEnsemblId( ensemblId );
        g.setOfficialSymbol( symbol );
        g.setName( symbol );
        cs2g.put( cs, Collections.singleton( g ) );
        platform.add( cs );
        return cs;
    }

    private GeneIdentifierMappingReport report( String... identifiers ) {
        List<DesignElementMapper> mappers = Arrays.asList( new NcbiIdDesignElementMapper( cs2g ),
                new EnsemblIdDesignElementMapper( cs2g ), new OfficialSymbolDesignElementMapper( cs2g ),
                new GeneNameDesignElementMapper( cs2g ) );
        return new GeneIdentifierMappingReport( mappers, platform, Arrays.asList( identifiers ) );
    }

    @Test
    void anIdIsUsedBeforeASymbol() {
        // "4536" is also the symbol of the second element, and the NCBI ID of the first
        CompositeSequence byId = element( 1, 4536, "ENSG1", "ND2" );
        element( 2, 7, "ENSG2", "4536" );
        GeneIdentifierMappingReport r = report( "4536" );
        assertThat( r.getResolved() ).containsEntry( "4536", byId );
    }

    @Test
    void anEnsemblIdWithAVersionResolvesAndASymbolIsTheLastResort() {
        CompositeSequence nd1 = element( 1, 4535, "ENSG00000198888", "MT-ND1" );
        CompositeSequence nd2 = element( 2, 4536, "ENSG00000198763", "MT-ND2" );
        GeneIdentifierMappingReport r = report( "ENSG00000198888.2", "MT-ND2" );
        assertThat( r.getResolved() ).containsEntry( "ENSG00000198888.2", nd1 ).containsEntry( "MT-ND2", nd2 );
        assertThat( r.summarize( 5 ) ).contains( "1 by Ensembl ID" ).contains( "1 by Official Symbol" );
    }

    @Test
    void aSymbolOnTwoElementsIsAmbiguousNotFirstWins() {
        element( 1, 1, "ENSG1", "DUP" );
        element( 2, 2, "ENSG2", "DUP" );
        GeneIdentifierMappingReport r = report( "DUP" );
        assertThat( r.getResolved() ).isEmpty();
        assertThat( r.getAmbiguous() ).containsExactly( "DUP" );
        assertThat( r.summarize( 5 ) ).contains( "1 are ambiguous" ).contains( "DUP" );
    }

    @Test
    void genesThatMatchNothingAreNamed() {
        element( 1, 1, "ENSG1", "A1BG" );
        GeneIdentifierMappingReport r = report( "A1BG", "MT-ND1", "FOO" );
        assertThat( r.getUnmapped() ).containsExactly( "FOO", "MT-ND1" );
        assertThat( r.getOverlap() ).isEqualTo( 1.0 / 3, org.assertj.core.data.Offset.offset( 0.001 ) );
        assertThat( r.summarize( 5 ) ).contains( "2 matched nothing" ).contains( "MT-ND1" );
    }

    @Test
    void aPreviousSymbolIsReadOnlyWhenItLeadsToOneFreeElement( @TempDir Path dir ) throws IOException {
        CompositeSequence lmtk1 = element( 1, 1, "ENSG1", "LMTK1" );
        element( 2, 2, "ENSG2", "TAKEN" );
        element( 3, 3, "ENSG3", "MERGED" );
        element( 4, 4, "ENSG4", "GENEA" );
        element( 5, 5, "ENSG5", "GENEB" );
        Path hgnc = Files.write( dir.resolve( "hgnc.txt" ), Arrays.asList(
                "hgnc_id\tsymbol\talias_symbol\tprev_symbol",
                "1\tLMTK1\tANALIAS\tAATK",
                "2\tTAKEN\t\tOLDTAKEN",
                "3\tMERGED\t\t\"OLD1|OLD2\"",
                "4\tGENEA\t\tSHARED",
                "5\tGENEB\t\tSHARED" ) );
        List<String> identifiers = Arrays.asList( "AATK", "ANALIAS", "TAKEN", "OLDTAKEN", "OLD1", "OLD2", "SHARED" );
        List<DesignElementMapper> mappers = new ArrayList<>( Arrays.asList( new NcbiIdDesignElementMapper( cs2g ),
                new EnsemblIdDesignElementMapper( cs2g ), new OfficialSymbolDesignElementMapper( cs2g ) ) );
        PreviousSymbolDesignElementMapper previous = PreviousSymbolDesignElementMapper.create(
                HgncPreviousSymbols.read( hgnc ), mappers, platform, identifiers );
        mappers.add( previous );
        GeneIdentifierMappingReport r = new GeneIdentifierMappingReport( mappers, platform, identifiers );

        assertThat( previous.getRenames() ).containsExactly( entry( "AATK", "LMTK1" ) );
        assertThat( r.getResolved() ).containsEntry( "AATK", lmtk1 ).containsOnlyKeys( "AATK", "TAKEN" );
        assertThat( r.summarize( 10 ) ).contains( "1 by HGNC previous symbol" );
    }
}

