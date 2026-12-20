/*
 * The Gemma project
 *
 * Copyright (c) 2006 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package ubic.gemma.core.loader.genome.gene.ncbi;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.HashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author keshav
 */
import ubic.gemma.core.loader.genome.gene.ncbi.model.NCBIGeneInfo;

public class NCBIGeneParserTest {

    @Test
    public void testParseGene2Accession() throws Exception {
        InputStream is = new GZIPInputStream( new ClassPathResource( "/data/loader/genome/gene/gene2accession.sample.gz" ).getInputStream() );
        NcbiGene2AccessionParser ncbiGene2AccessionParser = new NcbiGene2AccessionParser();
        ncbiGene2AccessionParser.geneInfo = new HashMap<>();
        ncbiGene2AccessionParser.parse( is, new ArrayBlockingQueue<NcbiGeneData>( 10 ) );
        assertEquals( 100, ncbiGene2AccessionParser.getCount() );
    }

    @Test
    public void testParseGeneInfo() throws Exception {
        InputStream is = new GZIPInputStream( new ClassPathResource( "/data/loader/genome/gene/gene_info.sample.gz" ).getInputStream() );
        NcbiGeneInfoParser ncbiGeneInfoParser = new NcbiGeneInfoParser();
        ncbiGeneInfoParser.setFilter( false );
        ncbiGeneInfoParser.parse( is );
        assertEquals( 99, ncbiGeneInfoParser.getResults().size() );
    }

    @Test
    public void testAuthoritySymbolAndNameAreUsedWhenPresent() {
        String line = "9606\t4535\tND1\t-\tMTND1\tHGNC:HGNC:7455|Ensembl:ENSG00000198888\tMT\t-\tNADH dehydrogenase, subunit 1 (complex I)\tprotein-coding\tMT-ND1\tmitochondrially encoded NADH dehydrogenase 1\tO\tother\t20240101\t-";
        NCBIGeneInfo info = new NcbiGeneInfoParser().parseOneLine( line );
        assertEquals( "ND1", info.getDefaultSymbol() );
        ubic.gemma.model.genome.Gene gene = new NcbiGeneConverter().convert( info );
        assertEquals( "MT-ND1", gene.getOfficialSymbol() );
        assertEquals( "mitochondrially encoded NADH dehydrogenase 1", gene.getOfficialName() );
        String plain = line.replace( "\tMT-ND1\tmitochondrially encoded NADH dehydrogenase 1\t", "\t-\t-\t" );
        gene = new NcbiGeneConverter().convert( new NcbiGeneInfoParser().parseOneLine( plain ) );
        assertEquals( "ND1", gene.getOfficialSymbol() );
        assertEquals( "NADH dehydrogenase, subunit 1 (complex I)", gene.getOfficialName() );
    }

}
