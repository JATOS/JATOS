package models.common;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import models.common.StudyResultUsage.Key;

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * Internal usage counters; limits are configured separately. The result data size is not stored in this entity; it is
 * calculated and stored as 'dataSize' along the 'data', 'dataShort' fields in the ComponentResult table.
 */
@SuppressWarnings({"unused", "FieldCanBeLocal"})
@Entity
@IdClass(Key.class)
public class StudyResultUsage {

    /**
     * Identifies the study result the usage belongs to.
     */
    @Id
    private Long studyResultId;

    /**
     * Metric identifies what is counted.
     */
    @Id
    @Column(length = 100)
    private String metric;

    @Column(nullable = false)
    private long usage;

    protected StudyResultUsage() {
    }

    public StudyResultUsage(long studyResultId, String metric, long usage) {
        this.studyResultId = studyResultId;
        this.metric = metric;
        this.usage = usage;
    }

    public long getUsage() {
        return usage;
    }

    /**
     * Composite primary key used in the database table
     */
    public static class Key implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        public Long studyResultId;
        public String metric;

        public Key() {
        }

        public Key(long studyResultId, String metric) {
            this.studyResultId = studyResultId;
            this.metric = metric;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && Objects.equals(studyResultId, key.studyResultId)
                    && Objects.equals(metric, key.metric);
        }

        @Override
        public int hashCode() {
            return Objects.hash(studyResultId, metric);
        }
    }
}
