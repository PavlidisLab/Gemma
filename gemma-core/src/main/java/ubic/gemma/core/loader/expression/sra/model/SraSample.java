package ubic.gemma.core.loader.expression.sra.model;

import lombok.Data;

import jakarta.xml.bind.annotation.*;
import java.util.List;

@Data
@XmlAccessorType(XmlAccessType.FIELD)
public class SraSample {
    @XmlAttribute
    private String alias;
    @XmlAttribute
    private String accession;
    @XmlElement(name = "IDENTIFIERS")
    private SraIdentifiers identifiers;
    @XmlElement(name = "TITLE")
    private String title;
    @XmlElement(name = "SAMPLE_NAME")
    private SraSampleName sampleName;
    @XmlElementWrapper(name = "SAMPLE_ATTRIBUTES")
    @XmlElement(name = "SAMPLE_ATTRIBUTE")
    private List<SraSampleAttribute> attributes;
}
