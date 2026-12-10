package services.common;

import daos.common.StudyResultUsageDao;

import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public class StudyResultUsageService {

    private final StudyResultUsageDao usageDao;

    @Inject
    public StudyResultUsageService(StudyResultUsageDao usageDao) {
        this.usageDao = usageDao;
    }

    /**
     * Checks the limit and increments usage by a positive amount if permitted. A limit of -1 is unlimited, but usage is
     * still counted.
     */
    public boolean checkAndIncrement(String studyResultUuid, String metric, long amount, long limit) {
        if (metric == null || !metric.matches("[a-zA-Z0-9.]+") || metric.length() > 100)
            throw new IllegalArgumentException("Invalid usage metric");
        if (amount <= 0 || limit < -1) throw new IllegalArgumentException("Invalid usage amount or limit");
        long maximum = limit == -1 ? Long.MAX_VALUE : limit;
        return usageDao.checkAndIncrement(studyResultUuid, metric, amount, maximum);
    }
}
