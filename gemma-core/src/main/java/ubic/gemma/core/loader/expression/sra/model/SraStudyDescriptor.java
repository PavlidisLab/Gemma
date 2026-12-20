package ubic.gemma.core.loader.expression.sra.model;

import lombok.Data;

import jakarta.xml.bind.annotation.*;

@Data
@XmlAccessorType(XmlAccessType.FIELD)
public class SraStudyDescriptor {
    @XmlElement(name = "STUDY_TITLE")
    private String title;
    @XmlElement(name = "STUDY_ABSTRACT")
    private String studyAbstract;
}
