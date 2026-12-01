package ubic.gemma.core.loader.expression.sra.model;

import lombok.Data;

import jakarta.xml.bind.annotation.*;

@Data
@XmlAccessorType(XmlAccessType.FIELD)
public class SraSampleAttribute {
    @XmlElement(name = "TAG")
    private String tag;
    @XmlElement(name = "VALUE")
    private String value;
}
