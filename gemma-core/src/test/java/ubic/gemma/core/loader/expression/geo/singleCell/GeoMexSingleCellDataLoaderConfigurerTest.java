package ubic.gemma.core.loader.expression.geo.singleCell;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import ubic.gemma.core.config.SettingsConfig;
import ubic.gemma.core.context.TestComponent;
import ubic.gemma.core.loader.expression.geo.GeoFamilyParser;
import ubic.gemma.core.loader.expression.geo.model.GeoSample;
import ubic.gemma.core.loader.expression.geo.model.GeoSeries;
import ubic.gemma.core.loader.expression.geo.service.*;
import ubic.gemma.core.loader.expression.singleCell.MexSingleCellDataLoaderConfig;
import ubic.gemma.core.loader.expression.singleCell.SingleCellDataLoader;
import ubic.gemma.core.loader.expression.singleCell.TenXCellRangerUtils;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCell10xMexFilter;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCellDataTransformationFactory;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCellTransformationConfig;
import ubic.gemma.core.loader.util.ftp.FTPClientFactory;
import ubic.gemma.core.loader.util.ftp.FTPConfig;
import ubic.gemma.core.util.concurrent.Executors;
import ubic.gemma.core.util.test.BaseTest5;
import ubic.gemma.core.util.test.NetworkAvailable;
import ubic.gemma.core.util.test.NetworkAvailableExtension;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.zip.GZIPInputStream;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ContextConfiguration
@Tag("integration")
@NetworkAvailable(url = "ftp://ftp.ncbi.nlm.nih.gov/geo/series/")
@ExtendWith(NetworkAvailableExtension.class)
public class GeoMexSingleCellDataLoaderConfigurerTest extends BaseTest5 {

    @Configuration
    @TestComponent
    @Import({ SettingsConfig.class, FTPConfig.class, SingleCellTransformationConfig.class })
    static class Config {

    }

    @Autowired
    private FTPClientFactory ftpClientFactory;

    @Autowired
    private SingleCellDataTransformationFactory singleCellDataTransformationFactory;

    @Value("${gemma.download.path}/singleCellData/GEO")
    private Path downloadDir;

    @Value("${cellranger.dir}")
    private Path cellRangerPrefix;

    @Test
    public void testDetect10xUnfiltered10XData() throws IOException {
        GeoSample sample = readSeriesFromGeo( "GSE269482" ).getSamples().stream()
                .findFirst()
                .orElseThrow( () -> new RuntimeException( "No sample found in GSE269482." ) );
        assertTrue( TenXCellRangerUtils.detect10x( sample.getDataProcessing() ) );
        assertTrue( TenXCellRangerUtils.detect10xUnfiltered( sample.getDataProcessing() ) );
    }

    @Test
    public void testGSE269482() throws IOException, NoSingleCellDataFoundException {
        testUnfiltered10xDataset( "GSE269482", "GSM8316309", "Mus musculus", "SC3Pv3-polyA-OCM" );
    }

    /**
     * This is an older single-cell dataset with many typos in the GEO record.
     */
    @Test
    @Tag("slow")
    public void testGSE217511() throws IOException, NoSingleCellDataFoundException {
        testUnfiltered10xDataset( "GSE217511", "GSM6720852", "Homo sapiens", "SC3Pv3-polyA" );
    }

    @Test
    @Tag("slow")
    public void testGSE178226() throws NoSingleCellDataFoundException, IOException {
        testUnfiltered10xDataset( "GSE178226", "GSM5384778", "Mus musculus", "SC3Pv3-polyA" );
    }

    @Test
    @Tag("slow")
    public void testGSE280175() throws NoSingleCellDataFoundException, IOException {
        testUnfiltered10xDataset( "GSE280175", "GSM8591175", "Homo sapiens", null );
    }

    @Test
    @Tag("slow")
    public void testGSE221042() throws NoSingleCellDataFoundException, IOException {
        testUnfiltered10xDataset( "GSE221042", "GSM6841143", "Homo sapiens", "SC3Pv3-polyA" );
    }

    @Test
    public void testGSE223423() throws NoSingleCellDataFoundException, IOException {
        testUnfiltered10xDataset( "GSE223423", "GSM6948202", "Mus musculus", "SC3Pv3-polyA" );
    }

    @Test
    @Tag("slow")
    public void testGSE143355() throws NoSingleCellDataFoundException, IOException {
        // the extraction protocol does not specify if it's 3' or 5' v3
        testUnfiltered10xDataset( "GSE143355", "GSM4257550", "Mus musculus", null );
    }

    @Test
    public void testGSE198033() throws NoSingleCellDataFoundException, IOException {
        testUnfiltered10xDataset( "GSE198033", "GSM5936167", "Homo sapiens", "SC3Pv3-polyA" );
    }

    @Test
    @Tag("slow")
    public void testGSE132355() throws NoSingleCellDataFoundException, IOException {
        testUnfiltered10xDataset( "GSE132355", "GSM3860733", "Mus musculus", null );
    }

    @Test
    @Tag("slow")
    public void testGSE295078() throws NoSingleCellDataFoundException, IOException {
        // TODO: this is a dataset with a 5' chemistry
        testUnfiltered10xDataset( "GSE295078", "GSM8941791", "Mus musculus", null );
    }

    @Test
    public void testGSE255369() throws IOException {
        // data is not in GEO, so just use a small placeholder matrix. The sample's description mentions both the
        // filtered and the raw matrix ("filter UMI and raw UMI"), so it cannot decide: the matrix does, and 70% of
        // its barcodes have under 500 UMIs.
        Path mexDir = Files.createTempDirectory( "GSE255369" );
        Path sampleDir = Files.createDirectory( mexDir.resolve( "GSM8070652" ) );
        try ( java.io.Writer w = new java.io.OutputStreamWriter( new java.util.zip.GZIPOutputStream( Files.newOutputStream( sampleDir.resolve( "matrix.mtx.gz" ) ) ), java.nio.charset.StandardCharsets.UTF_8 ) ) {
            w.write( "%%MatrixMarket matrix coordinate integer general\n" );
            w.write( "1 10 10\n" );
            for ( int c = 1; c <= 10; c++ ) {
                w.write( "1 " + c + " " + ( c <= 3 ? 1000 : 5 ) + "\n" );
            }
        }
        GeoSeries series = readSeriesFromGeo( "GSE255369" );
        series.getSamples().stream()
                .filter( s -> s.getGeoAccession() != null && s.getGeoAccession().equals( "GSM8070652" ) )
                .findFirst()
                .orElseThrow( () -> new RuntimeException( "No sample GSM8070652 found in GSE255369." ) );
        GeoMexSingleCellDataLoaderConfigurer configurer = new GeoMexSingleCellDataLoaderConfigurer( mexDir, series, singleCellDataTransformationFactory );
        assertTrue( configurer.detect10x( "GSM8070652", sampleDir ) );
        assertTrue( configurer.detectUnfiltered( "GSM8070652", sampleDir ) );
        assertEquals( "Mus musculus", configurer.detect10xGenome( "GSM8070652", sampleDir ) );
        assertEquals( "SC3Pv3-polyA-OCM", configurer.detect10xChemistry( "GSM8070652", sampleDir ) );
    }

    private void testUnfiltered10xDataset( String seriesName, String sampleName, String expectedTaxa, String expectedChemistry ) throws IOException, NoSingleCellDataFoundException {
        GeoSeries series = readSeriesFromGeo( seriesName );
        GeoSample sample = series.getSamples().stream()
                .filter( s -> s.getGeoAccession() != null && s.getGeoAccession().equals( sampleName ) )
                .findFirst()
                .orElseThrow( () -> new RuntimeException( "No sample " + sampleName + " found in " + seriesName + "." ) );
        Path dataDir;
        try ( GeoSingleCellDetector detector = new GeoSingleCellDetector() ) {
            detector.setFTPClientFactory( ftpClientFactory );
            detector.setDownloadDirectory( downloadDir );
            dataDir = detector.downloadSingleCellData( sample );
        }
        GeoMexSingleCellDataLoaderConfigurer configurer = new GeoMexSingleCellDataLoaderConfigurer( dataDir, series, singleCellDataTransformationFactory );
        assertTrue( configurer.detect10x( sampleName, dataDir ) );
        assertTrue( configurer.detectUnfiltered( sampleName, dataDir ) );
        assertEquals( expectedTaxa, configurer.detect10xGenome( sampleName, dataDir ) );
        assertEquals( expectedChemistry, configurer.detect10xChemistry( sampleName, dataDir ) );
    }

    @Test
    @Tag("slow")
    public void testParallelFiltering() throws IOException, NoSingleCellDataFoundException {
        SingleCell10xMexFilter filter = singleCellDataTransformationFactory.getTransformation( SingleCell10xMexFilter.class );
        Assumptions.assumeTrue( filter.isCpuSupported(), "The current CPU does not support AVX instructions." );
        // The actual filter step shells out to the Cell Ranger binary; skip on hosts (e.g. dev Macs) without it.
        assumeThat( cellRangerPrefix.resolve( "bin/cellranger" ) ).exists();
        assumeThat( cellRangerPrefix.resolve( "external/anaconda/bin/python" ) ).exists();
        GeoSeries series = readSeriesFromGeo( "GSE269482" );
        Path dataDir;
        ExecutorService executor = Executors.newFixedThreadPool( 4 );
        try ( GeoSingleCellDetector detector = new GeoSingleCellDetector() ) {
            detector.setSingleCellDataTransformationFactory( singleCellDataTransformationFactory );
            detector.setFTPClientFactory( ftpClientFactory );
            detector.setDownloadDirectory( downloadDir );
            dataDir = detector.downloadSingleCellData( series );
            MexSingleCellDataLoaderConfig config = MexSingleCellDataLoaderConfig.builder()
                    .dataPath( dataDir )
                    .apply10xFilter( true )
                    .transformExecutor( Executors.newFixedThreadPool( 4 ) )
                    .build();
            // the filter is applied by the configurer, so this is enough to "test" it
            try ( SingleCellDataLoader ignored = detector.getSingleCellDataLoader( series, config ) ) {
                // pass
            }
        } finally {
            executor.shutdown();
        }
    }

    private GeoSeries readSeriesFromGeo( String accession ) throws IOException {
        URL url = GeoUtils.getUrl( accession, GeoSource.FTP, GeoFormat.SOFT, GeoScope.FAMILY, GeoAmount.FULL );
        try ( InputStream is = new GZIPInputStream( ftpClientFactory.openStream( url ) ) ) {
            GeoFamilyParser parser = new GeoFamilyParser();
            parser.parse( is );
            return requireNonNull( requireNonNull( parser.getUniqueResult() ).getSeriesMap().get( accession ) );
        }
    }
}
