package ubic.gemma.model.common.description;

/**
 * Enumerates various globally available {@link ExternalDatabase} by name.
 *
 * @author poirigui
 */
public final class ExternalDatabases {

    public static final String
            GEO = "GEO",
            SRA = "SRA",
            BIOPROJECT = "BioProject",
            BIOSAMPLE = "BioSample",
            ARRAY_EXPRESS = "ArrayExpress",
            BIO_STUDIES = "BioStudies",
            GENE = "gene",
            GO = "go",
            MULTIFUNCTIONALITY = "multifunctionality",
            GENE2CS = "gene2cs",
            PUBMED = "PubMed",
            ARXIV = "arXiv",
            BIORXIV = "bioRxiv",
            CELLXGENE = "CELLxGENE",
            GENBANK = "GenBank",
            UCSC_CELL_BROWSER = "UCSC Cell Browser",
            SYNAPSE = "Synapse",
            ZENODO = "Zenodo",
            // Cell-line name resolution (backup for the Cell Line Ontology) and mouse strain/genotype resolution.
            CELLOSAURUS = "Cellosaurus",
            MGI = "MGI",
            // Generic DOI namespace — the external database under which DOI-identified references are
            // stored (e.g. CrossRef-resolved preprints/articles not indexed by PubMed). Using one
            // deterministic name keeps DOI lookups idempotent regardless of the underlying source.
            DOI = "DOI";
}
