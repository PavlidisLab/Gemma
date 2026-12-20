package ubic.gemma.model.common.description;

/**
 * Enumeration of commonly used categories for referring to in the code.
 */
public final class Categories {

    /**
     * Indicate an uncategorized term.
     */
    public static final Category UNCATEGORIZED = new Category( null, null );

    // standard categories from EFO.factor.categories.txt
    public static final Category TREATMENT = new Category( "treatment", "http://www.ebi.ac.uk/efo/EFO_0000727" );
    public static final Category CELL_TYPE = new Category( "cell type", "http://www.ebi.ac.uk/efo/EFO_0000324" );
    public static final Category GENOTYPE = new Category( "genotype", "http://www.ebi.ac.uk/efo/EFO_0000513" );
    public static final Category ASSAY = new Category( "assay", "http://purl.obolibrary.org/obo/OBI_0000070" );
    public static final Category TIMEPOINT = new Category( "timepoint", "http://www.ebi.ac.uk/efo/EFO_0000724" );
    public static final Category BLOCK = new Category( "block", "http://www.ebi.ac.uk/efo/EFO_0005067" );
    public static final Category BIOLOGICAL_SEX = new Category( "biological sex", "http://purl.obolibrary.org/obo/PATO_0000047" );
    public static final Category ORGANISM_PART = new Category( "organism part", "http://www.ebi.ac.uk/efo/EFO_0000635" );
    public static final Category DEVELOPMENT_STAGE = new Category( "development stage", "http://www.ebi.ac.uk/efo/EFO_0000399" );
    public static final Category DISEASE = new Category( "disease", "http://purl.obolibrary.org/obo/MONDO_0000001" );

    /**
     * Represent a mask for a set of data.
     */
    public static final Category MASK = new Category( "mask", null );
}
