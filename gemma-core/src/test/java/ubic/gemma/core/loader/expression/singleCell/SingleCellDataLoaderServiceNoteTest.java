package ubic.gemma.core.loader.expression.singleCell;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class SingleCellDataLoaderServiceNoteTest {

    @Test
    public void appendNote_followsTheExistingDescription() {
        assertThat( SingleCellDataLoaderServiceImpl.appendNote( "10x MEX data loaded from 3 sets of files.", " Counts are ambient-corrected (SoupX). " ) )
                .isEqualTo( "10x MEX data loaded from 3 sets of files. Counts are ambient-corrected (SoupX)." );
    }

    @Test
    public void appendNote_becomesTheDescriptionWhenThereIsNone() {
        assertThat( SingleCellDataLoaderServiceImpl.appendNote( null, "Counts are ambient-corrected." ) ).isEqualTo( "Counts are ambient-corrected." );
        assertThat( SingleCellDataLoaderServiceImpl.appendNote( "  ", "Counts are ambient-corrected." ) ).isEqualTo( "Counts are ambient-corrected." );
    }
}
