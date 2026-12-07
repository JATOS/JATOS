# Add user/study configuration.

# --- !Ups

ALTER TABLE `User` ADD COLUMN `configuration` longtext;
ALTER TABLE `Study` ADD COLUMN `configuration` longtext;

# --- !Downs
# --- not supported
