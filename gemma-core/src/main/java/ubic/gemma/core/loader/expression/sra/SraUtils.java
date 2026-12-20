package ubic.gemma.core.loader.expression.sra;

import static ubic.gemma.core.util.StringUtils.urlEncode;

public class SraUtils {

    public static String getUri( String accession ) {
        return "https://www.ncbi.nlm.nih.gov/sra?term=" + urlEncode( accession );
    }

    public static String getBioProjectUri( String accession ) {
        return "https://www.ncbi.nlm.nih.gov/bioproject/" + urlEncode( accession );
    }

    public static String getBioSampleUri( String accession ) {
        return "https://www.ncbi.nlm.nih.gov/biosample/" + urlEncode( accession );
    }
}
