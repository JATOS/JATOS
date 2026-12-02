package models.gui;

import com.fasterxml.jackson.annotation.JsonIgnore;
import models.common.StudyLink;
import models.common.workers.WorkerType;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import play.data.validation.Constraints;
import play.data.validation.Constraints.Validatable;
import play.data.validation.ValidationError;

import java.util.ArrayList;
import java.util.List;

/**
 * Editable study-link properties and their validation rules.
 */
@Constraints.Validate
public class StudyLinkUpdateProperties implements Validatable<List<ValidationError>> {

    private boolean active = true;

    private String comment;

    @JsonIgnore
    private boolean update;

    @JsonIgnore
    private WorkerType workerType;

    @JsonIgnore
    private boolean activeSupplied;

    @JsonIgnore
    private boolean commentSupplied;

    public StudyLinkUpdateProperties() {
    }

    public StudyLinkUpdateProperties(StudyLink link) {
        update = true;
        workerType = link.getWorkerType();
        active = link.isActive();
        comment = link.getComment();
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        activeSupplied = true;
        this.active = active;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        commentSupplied = true;
        this.comment = comment;
    }

    @Override
    public List<ValidationError> validate() {
        var errors = new ArrayList<ValidationError>();
        if (update && !activeSupplied && !commentSupplied) {
            errors.add(new ValidationError("", "Expected active or comment."));
        }
        if (update && commentSupplied) {
            if (workerType != WorkerType.PERSONAL_SINGLE && workerType != WorkerType.PERSONAL_MULTIPLE) {
                errors.add(new ValidationError("comment", "Comments are only supported for personal study links."));
            }
            if (comment == null) {
                errors.add(new ValidationError("comment", "Comment must be a string."));
            }
        }
        if (comment != null && comment.length() > 255) {
            errors.add(new ValidationError("comment", "Comment too long"));
        }
        if (comment != null && !Jsoup.isValid(comment, Safelist.none())) {
            errors.add(new ValidationError("comment", "HTML is not allowed"));
        }
        return errors.isEmpty() ? null : errors;
    }

}
