package ubic.gemma.core.loader.expression.sra.model;

import lombok.Data;

import jakarta.xml.bind.annotation.*;

@Data
@XmlAccessorType(XmlAccessType.FIELD)
public class SraSampleName {
    @XmlElement(name = "TAXON_ID")
    private Integer taxonId;
    @XmlElement(name = "SCIENTIFIC_NAME")
    private String scientificName;
}
