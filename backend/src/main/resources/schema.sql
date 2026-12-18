CREATE TABLE IF NOT EXISTS accounts (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(64) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  role VARCHAR(10) NOT NULL
);
CREATE TABLE IF NOT EXISTS teacher_invites (
  code_hash CHAR(64) PRIMARY KEY,
  issuer BIGINT NOT NULL,
  expires_ms BIGINT NOT NULL,
  used BOOLEAN NOT NULL DEFAULT FALSE, FOREIGN KEY (issuer) REFERENCES accounts(id)
);
CREATE TABLE IF NOT EXISTS exams (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  owner BIGINT NOT NULL,
  title VARCHAR(120) NOT NULL,
  minutes INT NOT NULL,
  published BOOLEAN NOT NULL DEFAULT FALSE, FOREIGN KEY (owner) REFERENCES accounts(id)
);
CREATE TABLE IF NOT EXISTS questions (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  exam BIGINT NOT NULL,
  prompt VARCHAR(1000) NOT NULL,
  a VARCHAR(300) NOT NULL,
  b VARCHAR(300) NOT NULL,
  c VARCHAR(300) NOT NULL,
  d VARCHAR(300) NOT NULL,
  correct INT NOT NULL,
  points INT NOT NULL, FOREIGN KEY (exam) REFERENCES exams(id)
);
CREATE TABLE IF NOT EXISTS attempts (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  exam BIGINT NOT NULL,
  student BIGINT NOT NULL,
  deadline_ms BIGINT NOT NULL,
  submitted_ms BIGINT,
  score INT,
  total INT,
  UNIQUE (exam, student), FOREIGN KEY (exam) REFERENCES exams(id), FOREIGN KEY (student) REFERENCES accounts(id)
);
CREATE TABLE IF NOT EXISTS answers (
  attempt BIGINT NOT NULL,
  question BIGINT NOT NULL,
  choice INT NOT NULL,
  PRIMARY KEY (attempt, question), FOREIGN KEY (attempt) REFERENCES attempts(id), FOREIGN KEY (question) REFERENCES questions(id)
);

CREATE TABLE IF NOT EXISTS exam_windows (
  exam BIGINT PRIMARY KEY,
  opens_ms BIGINT NOT NULL,
  closes_ms BIGINT NOT NULL,
  FOREIGN KEY (exam) REFERENCES exams(id)
);
CREATE TABLE IF NOT EXISTS question_content (
  question BIGINT PRIMARY KEY,
  kind VARCHAR(10) NOT NULL,
  expected_text VARCHAR(2000),
  images LONGTEXT,
  FOREIGN KEY (question) REFERENCES questions(id)
);
CREATE TABLE IF NOT EXISTS written_answers (
  attempt BIGINT NOT NULL,
  question BIGINT NOT NULL,
  answer_text VARCHAR(4000) NOT NULL,
  PRIMARY KEY (attempt, question),
  FOREIGN KEY (attempt) REFERENCES attempts(id),
  FOREIGN KEY (question) REFERENCES questions(id)
);
CREATE TABLE IF NOT EXISTS short_marks (
  attempt BIGINT NOT NULL,
  question BIGINT NOT NULL,
  points INT NOT NULL,
  PRIMARY KEY (attempt, question),
  FOREIGN KEY (attempt) REFERENCES attempts(id),
  FOREIGN KEY (question) REFERENCES questions(id)
);

CREATE TABLE IF NOT EXISTS student_registrations (
  student BIGINT PRIMARY KEY,
  registered_ms BIGINT NOT NULL,
  FOREIGN KEY (student) REFERENCES accounts(id)
);

CREATE TABLE IF NOT EXISTS student_profiles (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  student BIGINT NOT NULL,
  display_name VARCHAR(60) NOT NULL,
  class_id INT NOT NULL,
  changed_ms BIGINT NOT NULL,
  INDEX (student, changed_ms, id),
  FOREIGN KEY (student) REFERENCES accounts(id)
);
CREATE TABLE IF NOT EXISTS exam_classes (
  exam BIGINT NOT NULL,
  class_id INT NOT NULL,
  PRIMARY KEY (exam, class_id),
  FOREIGN KEY (exam) REFERENCES exams(id)
);

CREATE TABLE IF NOT EXISTS deleted_exam_drafts (
  exam BIGINT PRIMARY KEY,
  deleted_ms BIGINT NOT NULL,
  FOREIGN KEY (exam) REFERENCES exams(id)
);
