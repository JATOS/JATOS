package models.gui;

import models.common.workers.WorkerType;
import play.data.validation.Constraints;
import play.data.validation.Constraints.Validatable;
import play.data.validation.ValidationError;

import java.util.ArrayList;
import java.util.List;

/**
 * DTO of a study code request + validation rules
 */
@Constraints.Validate
public class StudyCodeProperties implements Validatable<List<ValidationError>> {

    public static final String TYPE = "type";
    public static final String AMOUNT = "amount";

    private WorkerType type;

    private String comment;

    private int amount;

    public WorkerType getType() {
        return type;
    }

    public void setType(WorkerType type) {
        this.type = type;
    }

    public String getComment() {
        return this.comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public int getAmount() {
        return this.amount;
    }

    public void setAmount(int amount) {
        this.amount = amount;
    }

    @Override
    public List<ValidationError> validate() {
        List<ValidationError> errorList = new ArrayList<>();

        if (type == null) {
            errorList.add(new ValidationError(TYPE, "Invalid type"));
        }

        StudyLinkUpdateProperties linkProps = new StudyLinkUpdateProperties();
        linkProps.setComment(comment);
        List<ValidationError> commentErrors = linkProps.validate();
        if (commentErrors != null) errorList.addAll(commentErrors);

        if (amount <= 0 || amount > 1000) {
            errorList.add(new ValidationError(AMOUNT, "Amount must be > 0 and <= 1000"));
        }

        return errorList.isEmpty() ? null : errorList;
    }

}
