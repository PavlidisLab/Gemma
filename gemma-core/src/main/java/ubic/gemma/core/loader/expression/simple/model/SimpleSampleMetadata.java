package ubic.gemma.core.loader.expression.simple.model;

import lombok.Data;

import org.springframework.lang.Nullable;
import java.io.Serializable;
import java.util.Collection;
import java.util.HashSet;

@Data
public class SimpleSampleMetadata implements Serializable {

    private String name;
    @Nullable
    private String description;
    private SimplePlatformMetadata platformUsed;
    private Collection<SimpleCharacteristic> characteristics = new HashSet<>();
    @Nullable
    private SimpleDatabaseEntry accession;
    @Nullable
    private String libraryStrategy;
    @Nullable
    private String librarySelection;
    @Nullable
    private Boolean pairedReads;
}
