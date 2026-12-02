package models.common.workers;

import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import play.data.validation.ValidationError;

import java.util.List;

import static models.common.workers.WorkerType.PERSONAL_SINGLE;

/**
 * DB entity of the concrete Worker if a study is run as Personal Single Worker. This kind of worker is for an external
 * run. The worker can run the study only once. The worker is created by a JATOS user before the study is started.
 */
@Entity
@DiscriminatorValue(PersonalSingleWorker.WORKER_TYPE)
public class PersonalSingleWorker extends Worker {

    static final String WORKER_TYPE = "PersonalSingle";
    static final String SHORT_WORKER_TYPE = "ps";
    static final String UI_WORKER_TYPE = "Personal Single";

    public PersonalSingleWorker() {
    }

    @Override
    public WorkerType getWorkerType() {
        return PERSONAL_SINGLE;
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
