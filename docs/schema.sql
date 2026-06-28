-- ============================================================
--  PISMO — полная схема базы `bdauth`
--  Совместима и с десктоп-клиентом (Windows), и с Android.
--  Выполнять в phpMyAdmin / MySQL на базе bdauth.
-- ============================================================

-- Пользователи -------------------------------------------------
CREATE TABLE IF NOT EXISTS `users` (
  `id`       INT(10) UNSIGNED NOT NULL AUTO_INCREMENT,
  `login`    VARCHAR(64)  NOT NULL,
  `password` VARCHAR(255) NOT NULL,
  `Name`     VARCHAR(64)  NOT NULL DEFAULT '',
  `Surname`  VARCHAR(64)  NOT NULL DEFAULT '',
  `role`     VARCHAR(16)  NOT NULL DEFAULT 'teacher',  -- admin | teacher
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_login` (`login`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Личные сообщения --------------------------------------------
CREATE TABLE IF NOT EXISTS `messages` (
  `id`          INT(11) UNSIGNED NOT NULL AUTO_INCREMENT,
  `sender_id`   INT(10) UNSIGNED NOT NULL,
  `receiver_id` INT(10) UNSIGNED NOT NULL,
  `text`        TEXT         NOT NULL DEFAULT '',
  `image_data`  LONGBLOB              DEFAULT NULL,
  `audio_data`  LONGBLOB              DEFAULT NULL,
  `video_data`  LONGBLOB              DEFAULT NULL,
  `file_data`   LONGBLOB              DEFAULT NULL,
  `file_name`   VARCHAR(255)          DEFAULT NULL,
  `is_read`     TINYINT(1)   NOT NULL DEFAULT 0,
  `reply_to_id` INT(11) UNSIGNED      DEFAULT NULL,
  `edited_at`   DATETIME              DEFAULT NULL,
  `is_deleted`  TINYINT(1)   NOT NULL DEFAULT 0,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_conv` (`sender_id`, `receiver_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Группы -------------------------------------------------------
CREATE TABLE IF NOT EXISTS `group_chats` (
  `id`           INT(10) UNSIGNED NOT NULL AUTO_INCREMENT,
  `name`         VARCHAR(128) NOT NULL,
  `avatar_color` VARCHAR(16)           DEFAULT NULL,
  `created_by`   INT(10) UNSIGNED NOT NULL,
  `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `group_members` (
  `group_id` INT(10) UNSIGNED NOT NULL,
  `user_id`  INT(10) UNSIGNED NOT NULL,
  `is_admin` TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (`group_id`, `user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `group_messages` (
  `id`          INT(11) UNSIGNED NOT NULL AUTO_INCREMENT,
  `group_id`    INT(10) UNSIGNED NOT NULL,
  `sender_id`   INT(10) UNSIGNED NOT NULL,
  `text`        TEXT         NOT NULL DEFAULT '',
  `image_data`  LONGBLOB              DEFAULT NULL,
  `audio_data`  LONGBLOB              DEFAULT NULL,
  `video_data`  LONGBLOB              DEFAULT NULL,
  `file_data`   LONGBLOB              DEFAULT NULL,
  `file_name`   VARCHAR(255)          DEFAULT NULL,
  `reply_to_id` INT(11) UNSIGNED      DEFAULT NULL,
  `edited_at`   DATETIME              DEFAULT NULL,
  `is_deleted`  TINYINT(1)   NOT NULL DEFAULT 0,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_group` (`group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Блокировки ---------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_blocks` (
  `blocker_id` INT(10) UNSIGNED NOT NULL,
  `blocked_id` INT(10) UNSIGNED NOT NULL,
  PRIMARY KEY (`blocker_id`, `blocked_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Звонки -------------------------------------------------------
CREATE TABLE IF NOT EXISTS `call_sessions` (
  `id`          INT(10) UNSIGNED NOT NULL AUTO_INCREMENT,
  `caller_id`   INT(10) UNSIGNED NOT NULL,
  `callee_id`   INT(10) UNSIGNED      DEFAULT NULL,
  `group_id`    INT(10) UNSIGNED      DEFAULT NULL,
  `status`      VARCHAR(16)  NOT NULL DEFAULT 'ringing', -- ringing|active|rejected|ended
  `has_video`   TINYINT(1)   NOT NULL DEFAULT 0,
  `sdp_offer`   LONGTEXT              DEFAULT NULL,
  `sdp_answer`  LONGTEXT              DEFAULT NULL,
  `answered_at` DATETIME              DEFAULT NULL,
  `ended_at`    DATETIME              DEFAULT NULL,
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `call_participants` (
  `call_id`   INT(10) UNSIGNED NOT NULL,
  `user_id`   INT(10) UNSIGNED NOT NULL,
  `joined_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`call_id`, `user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ICE-кандидаты для WebRTC-сигнализации через БД --------------
CREATE TABLE IF NOT EXISTS `call_ice` (
  `id`         INT(11) UNSIGNED NOT NULL AUTO_INCREMENT,
  `call_id`    INT(10) UNSIGNED NOT NULL,
  `sender_id`  INT(10) UNSIGNED NOT NULL,
  `candidate`  TEXT NOT NULL,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_call` (`call_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
