ALTER TABLE scheduler_application.task_entity_aud
    ALTER COLUMN message TYPE varchar(2500),
    ALTER COLUMN post_actions_message TYPE varchar(2500);
