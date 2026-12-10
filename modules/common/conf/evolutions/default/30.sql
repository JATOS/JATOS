# Per-study-result usage, independently counted for each metric.

# --- !Ups
CREATE TABLE `StudyResultUsage` (
    `studyResultId` BIGINT NOT NULL,
    `metric` VARCHAR(100) NOT NULL,
    `usage` BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (`studyResultId`, `metric`),
    CONSTRAINT `fk_usage_study_result` FOREIGN KEY (`studyResultId`) REFERENCES `StudyResult` (`id`) ON DELETE CASCADE
);

INSERT INTO `StudyResultUsage` (`studyResultId`, `metric`, `usage`)
SELECT `id`, 'ai.openai.proxy.calls', `openAiApiCount` FROM `StudyResult` WHERE `openAiApiCount` > 0;

ALTER TABLE `StudyResult` DROP COLUMN `openAiApiCount`;

# --- !Downs
# --- not supported
