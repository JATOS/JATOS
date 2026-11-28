# Instance-local study connections and HTTPS credentials. No prototype JSON migration.

# --- !Ups

CREATE TABLE `StudyConnections` (
    `study_id` bigint NOT NULL PRIMARY KEY,
    `gitUrl` varchar(2048),
    `gitRef` varchar(255),
    `localFolderPath` varchar(4096),
    `anonymous` boolean NOT NULL DEFAULT false,
    CONSTRAINT `FK_study_connections_study` FOREIGN KEY (`study_id`) REFERENCES `Study` (`id`) ON DELETE CASCADE
);

CREATE TABLE `GitCredentials` (
    `id` bigint NOT NULL AUTO_INCREMENT PRIMARY KEY,
    `study_connections_id` bigint UNIQUE,
    `user_username` varchar(255) UNIQUE,
    `username` varchar(255) NOT NULL,
    `encryptedSecret` longtext NOT NULL,
    `origin` varchar(512) NOT NULL,
    `createdAt` timestamp NOT NULL,
    CONSTRAINT `FK_git_credentials_connection` FOREIGN KEY (`study_connections_id`) REFERENCES `StudyConnections` (`study_id`) ON DELETE CASCADE,
    CONSTRAINT `FK_git_credentials_user` FOREIGN KEY (`user_username`) REFERENCES `User` (`username`) ON DELETE CASCADE,
    CONSTRAINT `CK_git_credentials_owner` CHECK (
        (`study_connections_id` IS NOT NULL AND `user_username` IS NULL) OR
        (`study_connections_id` IS NULL AND `user_username` IS NOT NULL)
    )
);

# --- !Downs
# --- not supported
