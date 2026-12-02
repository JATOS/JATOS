package models.common;

import jakarta.persistence.*;
import models.common.workers.Worker;
import models.common.workers.WorkerType;
import models.common.workers.WorkerTypeConverter;
import org.apache.commons.lang3.RandomStringUtils;

import java.util.Objects;

/**
 * DB entity of a study link that can be used to run a study.
 */
@Entity
@Table(name = "StudyLink")
public class StudyLink {

    @Id
    private String studyCode;

    /**
     * The Batch this study link belongs to
     */
    @OneToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "batch_id")
    private Batch batch;

    /**
     * Worker is only set if one of the 'personal' workers (Personal Single or Personal Multiple)
     */
    @OneToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "worker_id")
    private Worker worker;

    /**
     * Always set, but especially important for all 'general' workers (General Single, General Multiple, MTurk) and the
     * Jatos worker since they don't set the worker.
     */
    @Convert(converter = WorkerTypeConverter.class)
    private WorkerType workerType;

    /**
     * Only an active study link can be used to run a study
     */
    private boolean active = true;

    @Column
    private String comment;

    public StudyLink() {
    }

    public StudyLink(Batch batch, Worker worker) {
        this(batch, worker.getWorkerType());
        this.worker = worker;
    }

    public StudyLink(Batch batch, WorkerType workerType) {
        this.studyCode = RandomStringUtils.insecure().nextAlphanumeric(11);
        this.workerType = workerType;
        this.batch = batch;
    }

    public String getStudyCode() {
        return studyCode;
    }

    public void setStudyCode(String studyCode) {
        this.studyCode = studyCode;
    }

    public Batch getBatch() {
        return batch;
    }

    public void setBatch(Batch batch) {
        this.batch = batch;
    }

    public Worker getWorker() {
        return worker;
    }

    public void setWorker(Worker worker) {
        this.worker = worker;
    }

    public WorkerType getWorkerType() {
        return workerType;
    }

    public void setWorkerType(WorkerType workerType) {
        this.workerType = workerType;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    @Override
    public int hashCode() {
        return Objects.hash(getStudyCode());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof StudyLink other)) return false;
        return Objects.equals(getStudyCode(), other.getStudyCode());
    }

}
