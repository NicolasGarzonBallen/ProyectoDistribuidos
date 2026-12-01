#!/bin/bash
# Crea las 4 bases independientes y un usuario por modulo (sin permisos cruzados).
set -e
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE DATABASE IF NOT EXISTS students_db;
CREATE DATABASE IF NOT EXISTS subjects_db;
CREATE DATABASE IF NOT EXISTS inscriptions_db;
CREATE DATABASE IF NOT EXISTS auth_db;

CREATE USER IF NOT EXISTS 'students_user'@'%' IDENTIFIED BY '${STUDENTS_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'subjects_user'@'%' IDENTIFIED BY '${SUBJECTS_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'inscriptions_user'@'%' IDENTIFIED BY '${INSCRIPTIONS_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'auth_user'@'%' IDENTIFIED BY '${AUTH_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON students_db.* TO 'students_user'@'%';
GRANT ALL PRIVILEGES ON subjects_db.* TO 'subjects_user'@'%';
GRANT ALL PRIVILEGES ON inscriptions_db.* TO 'inscriptions_user'@'%';
GRANT ALL PRIVILEGES ON auth_db.* TO 'auth_user'@'%';
FLUSH PRIVILEGES;
SQL
