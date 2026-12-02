package models.common.workers;

import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import play.data.validation.ValidationError;

import java.util.List;

import static models.common.workers.WorkerType.PERSONAL_MULTIPLE;

/**
 * DB entity of the concrete Worker for a Personal Multiple Run (worker for an external run that can be used multiple
 * times and always assigns the results to the same worker).
 */
@Entity
@DiscriminatorValue(PersonalMultipleWorker.WORKER_TYPE)
public class PersonalMultipleWorker extends Worker {

    static final String WORKER_TYPE = "PersonalMultiple";
    static final String SHORT_WORKER_TYPE = "pm";
    static final String UI_WORKER_TYPE = "Personal Multiple";

    public PersonalMultipleWorker() {
    }

    @Override
    public WorkerType getWorkerType() {
        return PERSONAL_MULTIPLE;
    }

    @Override
    public String generateConfirmationCode() {
        return null;
    }

    @Override
    public List<ValidationError> validate() {
        return null;
    }

}
