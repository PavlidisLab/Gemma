package ubic.gemma.core.analysis.preprocess.batcheffects;

import org.junit.jupiter.api.Test;
import ubic.gemma.model.common.description.DatabaseEntry;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.biomaterial.BioMaterial;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A sample is matched to its FASTQ header on its accession when it has one, otherwise on its name.
 */
class BatchInfoHeaderKeyTest {

    private static BioAssay assay( String name, String accession, String sampleName ) {
        BioAssay ba = new BioAssay();
        ba.setName( name );
        if ( accession != null ) {
            DatabaseEntry de = new DatabaseEntry();
            de.setAccession( accession );
            ba.setAccession( de );
        }
        BioMaterial bm = new BioMaterial();
        bm.setName( sampleName );
        ba.setSampleUsed( bm );
        return ba;
    }

    @Test
    void anAccessionIsMatchedFirst() {
        Map<String, String> h = new HashMap<>();
        h.put( "GSM1", "a" );
        h.put( "s1", "b" );
        assertThat( BatchInfoPopulationServiceImpl.findHeaderKey( assay( "s1", "GSM1", "s1" ), h ) ).isEqualTo( "GSM1" );
    }

    @Test
    void aSampleWithoutAnAccessionIsMatchedOnItsBioAssayName() {
        Map<String, String> h = Collections.singletonMap( "s1", "a" );
        assertThat( BatchInfoPopulationServiceImpl.findHeaderKey( assay( "s1", null, "other" ), h ) ).isEqualTo( "s1" );
    }

    @Test
    void aSampleWithoutAnAccessionFallsBackToItsBioMaterialName() {
        Map<String, String> h = Collections.singletonMap( "bm1", "a" );
        assertThat( BatchInfoPopulationServiceImpl.findHeaderKey( assay( "s1", null, "bm1" ), h ) ).isEqualTo( "bm1" );
    }

    @Test
    void aSampleWithNoEntryIsNotMatched() {
        Map<String, String> h = Collections.singletonMap( "x", "a" );
        assertThat( BatchInfoPopulationServiceImpl.findHeaderKey( assay( "s1", null, "bm1" ), h ) ).isNull();
    }
}
