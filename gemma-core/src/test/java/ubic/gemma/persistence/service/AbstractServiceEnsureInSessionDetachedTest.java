package ubic.gemma.persistence.service;

import org.junit.jupiter.api.Test;
import ubic.gemma.model.common.Identifiable;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Detached input whose hash code cannot be computed, as for a data vector whose experiment is an uninitialized proxy.
 */
class AbstractServiceEnsureInSessionDetachedTest {

    private static class Item implements Identifiable {

        private final Long id;

        private Item( Long id ) {
            this.id = id;
        }

        @Override
        public Long getId() {
            return id;
        }

        @Override
        public int hashCode() {
            throw new IllegalStateException( "no session" );
        }
    }

    private static class MyService extends AbstractService<Item> {

        private MyService( BaseDao<Item> dao ) {
            super( dao );
        }

        Collection<Item> ensure( Collection<Item> items ) {
            return ensureInSession( items );
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void testOrderIsKeptWhenEntitiesCannotBeHashed() {
        BaseDao<Item> dao = mock();
        when( dao.getElementClass() ).thenReturn( ( Class ) Item.class );
        when( dao.load( anyLong() ) ).thenAnswer( a -> new Item( a.getArgument( 0 ) ) );
        when( dao.load( anyCollection() ) ).thenAnswer( a -> {
            List<Item> loaded = new ArrayList<>();
            for ( Long id : ( Collection<Long> ) a.getArgument( 0 ) ) {
                loaded.add( new Item( id ) );
            }
            Collections.shuffle( loaded, new Random( 1 ) );
            return loaded;
        } );

        List<Item> input = new ArrayList<>();
        for ( long k = 1; k <= 50; k++ ) {
            input.add( new Item( k * 7 % 53 ) );
        }

        Collection<Item> result = new MyService( dao ).ensure( input );

        assertThat( result ).extracting( Item::getId )
                .containsExactlyElementsOf( input.stream().map( Item::getId ).toList() );
    }
}
