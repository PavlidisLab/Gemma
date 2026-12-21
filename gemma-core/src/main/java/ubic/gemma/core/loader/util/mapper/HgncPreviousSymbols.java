package ubic.gemma.core.loader.util.mapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Reads the previous symbols from HGNC's tab-delimited gene table ({@code hgnc_complete_set.txt}), using its
 * {@code symbol} and {@code prev_symbol} columns. Aliases are not read.
 */
public class HgncPreviousSymbols {

    /**
     * @return previous symbol to current symbol, only for previous symbols that belong to exactly one gene and are not
     * the current symbol of any
     */
    public static Map<String, String> read( Path file ) throws IOException {
        try ( BufferedReader reader = Files.newBufferedReader( file, StandardCharsets.UTF_8 ) ) {
            String header = reader.readLine();
            if ( header == null ) {
                throw new IllegalArgumentException( file + " is empty." );
            }
            List<String> columns = Arrays.asList( header.split( "\t", -1 ) );
            int symbolColumn = columns.indexOf( "symbol" ), previousColumn = columns.indexOf( "prev_symbol" );
            if ( symbolColumn < 0 || previousColumn < 0 ) {
                throw new IllegalArgumentException( file + " does not have the 'symbol' and 'prev_symbol' columns of an HGNC gene table." );
            }
            Set<String> current = new HashSet<>();
            Map<String, Set<String>> previous = new HashMap<>();
            for ( String line = reader.readLine(); line != null; line = reader.readLine() ) {
                String[] fields = line.split( "\t", -1 );
                if ( fields.length <= symbolColumn ) {
                    continue;
                }
                String symbol = fields[symbolColumn].trim();
                current.add( symbol );
                if ( fields.length <= previousColumn ) {
                    continue;
                }
                for ( String p : fields[previousColumn].replace( "\"", "" ).split( "\\|" ) ) {
                    if ( !p.trim().isEmpty() ) {
                        previous.computeIfAbsent( p.trim(), k -> new HashSet<>() ).add( symbol );
                    }
                }
            }
            Map<String, String> result = new HashMap<>();
            previous.forEach( ( p, symbols ) -> {
                if ( symbols.size() == 1 && !current.contains( p ) ) {
                    result.put( p, symbols.iterator().next() );
                }
            } );
            return result;
        }
    }
}
