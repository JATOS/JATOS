# Move personal-worker comments to study links and repair legacy result references.

# --- !Ups
ALTER TABLE `StudyLink` ADD COLUMN `comment` varchar(255) DEFAULT NULL;
UPDATE `StudyLink` SET `comment` = (
    SELECT w.comment FROM `Worker` w WHERE w.id = StudyLink.worker_id
    AND w.workerType IN ('PersonalSingle', 'PersonalMultiple')
);
UPDATE `StudyResult` SET `studyLink_studyCode` = (
    SELECT MIN(sl.studyCode) FROM `StudyLink` sl
    WHERE sl.worker_id = StudyResult.worker_id AND sl.batch_id = StudyResult.batch_id
)
WHERE (studyLink_studyCode IS NULL OR studyLink_studyCode = '')
    AND worker_id IN (SELECT id FROM `Worker` WHERE workerType IN ('PersonalSingle', 'PersonalMultiple'));

ALTER TABLE `Worker` DROP COLUMN `comment`;

# --- !Downs
-- Not supported
