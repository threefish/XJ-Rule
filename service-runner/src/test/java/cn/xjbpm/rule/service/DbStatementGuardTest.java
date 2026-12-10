/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DbStatementGuardTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DbStatementGuardTest {

    private static void rejected(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(IllegalArgumentException.class);
    }

    // ---------- 只读查询 ----------

    @Test
    void allowsPlainSelectAndTrimsTrailingSemicolon() {
        assertThat(DbStatementGuard.validateQuery("SELECT 1")).isEqualTo("SELECT 1");
        assertThat(DbStatementGuard.validateQuery("select id, name from t where id > 1;"))
                .isEqualTo("select id, name from t where id > 1");
        assertThat(DbStatementGuard.validateQuery("SELECT `from` FROM `t`")).isNotEmpty();
    }

    @Test
    void stripsComments() {
        assertThat(DbStatementGuard.validateQuery("/* c */ SELECT 1 -- tail"))
                .isEqualTo("SELECT 1");
        assertThat(DbStatementGuard.validateQuery("# head\nSELECT 1 /* mid ; */"))
                .isEqualTo("SELECT 1");
    }

    @Test
    void ignoresCommentLikeContentInsideStrings() {
        assertThat(DbStatementGuard.validateQuery("SELECT '/*! not a comment */', '-- not a comment'"))
                .isNotEmpty();
        assertThat(DbStatementGuard.validateQuery("SELECT 'a;b', 'it''s'")).isNotEmpty();
    }

    @Test
    void rejectsExecutableComments() {
        rejected(() -> DbStatementGuard.validateQuery("/*!50000 SELECT 1 */"));
    }

    @Test
    void rejectsUnterminatedStrings() {
        rejected(() -> DbStatementGuard.validateQuery("SELECT 'oops"));
    }

    @Test
    void rejectsMultipleStatements() {
        rejected(() -> DbStatementGuard.validateQuery("SELECT 1; DROP TABLE t"));
        rejected(() -> DbStatementGuard.validateQuery("SELECT 1;;"));
        rejected(() -> DbStatementGuard.validateQuery("SELECT 1 /* x */; SELECT 2"));
    }

    @Test
    void rejectsMultiStatementHiddenByBackslashAmbiguity() {
        // MySQL 默认把 \' 当转义；NO_BACKSLASH_ESCAPES 下这里会变成两条语句
        rejected(() -> DbStatementGuard.validateQuery("SELECT 'a\\'; DROP TABLE t; -- '"));
    }

    @Test
    void allowsTrailingSemicolonFollowedByComment() {
        assertThat(DbStatementGuard.validateQuery("SELECT 1; -- done")).isEqualTo("SELECT 1");
        assertThat(DbStatementGuard.validateQuery("SELECT 1 # done")).isEqualTo("SELECT 1");
    }

    @Test
    void handlesCte() {
        assertThat(DbStatementGuard.validateQuery(
                "WITH RECURSIVE cte AS (SELECT 1 AS n) SELECT * FROM cte")).isNotEmpty();
        rejected(() -> DbStatementGuard.validateQuery("WITH c AS (SELECT 1) DELETE FROM t"));
    }

    @Test
    void allowsExplainSelectOnly() {
        assertThat(DbStatementGuard.validateQuery("EXPLAIN SELECT * FROM t")).isNotEmpty();
        assertThat(DbStatementGuard.validateQuery("EXPLAIN FORMAT=JSON SELECT * FROM t")).isNotEmpty();
        rejected(() -> DbStatementGuard.validateQuery("EXPLAIN ANALYZE SELECT * FROM t"));
        rejected(() -> DbStatementGuard.validateQuery("EXPLAIN DELETE FROM t"));
    }

    @Test
    void allowsDescribe() {
        assertThat(DbStatementGuard.validateQuery("DESC t")).isEqualTo("DESC t");
        assertThat(DbStatementGuard.validateQuery("DESCRIBE t")).isEqualTo("DESCRIBE t");
        rejected(() -> DbStatementGuard.validateQuery("DESC t; DELETE FROM t"));
    }

    @Test
    void rejectsWriteAndDdlInsideQuery() {
        rejected(() -> DbStatementGuard.validateQuery("SELECT * FROM t FOR UPDATE"));
        rejected(() -> DbStatementGuard.validateQuery("SELECT * FROM t FOR SHARE"));
        rejected(() -> DbStatementGuard.validateQuery("SELECT * FROM t LOCK IN SHARE MODE"));
        rejected(() -> DbStatementGuard.validateQuery("SELECT * FROM t INTO OUTFILE '/tmp/x'"));
        rejected(() -> DbStatementGuard.validateQuery("SELECT (SELECT 1 INTO @x)"));
        rejected(() -> DbStatementGuard.validateQuery("SELECT LOAD_FILE('/etc/passwd')"));
        rejected(() -> DbStatementGuard.validateQuery("SHOW TABLES"));
        rejected(() -> DbStatementGuard.validateQuery("SET @a = 1"));
        rejected(() -> DbStatementGuard.validateQuery("CALL some_proc()"));
    }

    // ---------- 数据写入 ----------

    @Test
    void allowsInsertUpdateDeleteReplace() {
        assertThat(DbStatementGuard.validateWrite("INSERT INTO t (a, b) VALUES (1, 'x');"))
                .isEqualTo("INSERT INTO t (a, b) VALUES (1, 'x')");
        assertThat(DbStatementGuard.validateWrite("INSERT INTO t SET a = 1")).isNotEmpty();
        assertThat(DbStatementGuard.validateWrite("REPLACE INTO t (id) VALUES (1)")).isNotEmpty();
        assertThat(DbStatementGuard.validateWrite("UPDATE t SET a = 1 WHERE id = 2")).isNotEmpty();
        assertThat(DbStatementGuard.validateWrite("DELETE FROM t WHERE id = 2")).isNotEmpty();
        assertThat(DbStatementGuard.validateWrite("INSERT INTO t SELECT * FROM u")).isNotEmpty();
        assertThat(DbStatementGuard.validateWrite(
                "INSERT INTO t (a) VALUES (1) ON DUPLICATE KEY UPDATE a = 2")).isNotEmpty();
    }

    @Test
    void requiresTopLevelWhereForUpdateAndDelete() {
        rejected(() -> DbStatementGuard.validateWrite("UPDATE t SET a = 1"));
        rejected(() -> DbStatementGuard.validateWrite("DELETE FROM t"));
        rejected(() -> DbStatementGuard.validateWrite("UPDATE t SET a = (SELECT b FROM u WHERE u.id = t.id)"));
        rejected(() -> DbStatementGuard.validateWrite("UPDATE t SET a = 'WHERE'"));
    }

    @Test
    void allowsSubqueryWhereOnlyWhenOuterWhereExists() {
        assertThat(DbStatementGuard.validateWrite(
                "DELETE FROM t WHERE id IN (SELECT id FROM u)")).isNotEmpty();
        assertThat(DbStatementGuard.validateWrite(
                "UPDATE t SET a = 1 WHERE id IN (SELECT id FROM u)")).isNotEmpty();
    }

    @Test
    void rejectsDdlAndOtherStatementsInWrite() {
        rejected(() -> DbStatementGuard.validateWrite("SELECT 1"));
        rejected(() -> DbStatementGuard.validateWrite("TRUNCATE TABLE t"));
        rejected(() -> DbStatementGuard.validateWrite("DROP TABLE t"));
        rejected(() -> DbStatementGuard.validateWrite("SET @a = 1"));
        rejected(() -> DbStatementGuard.validateWrite("COMMIT"));
        rejected(() -> DbStatementGuard.validateWrite("UPDATE t SET a = 1 WHERE id = 1; DROP TABLE t"));
    }

    @Test
    void rejectsCteWrite() {
        rejected(() -> DbStatementGuard.validateWrite("WITH c AS (SELECT 1) DELETE FROM t WHERE id = 1"));
    }

    // ---------- 结构变更 ----------

    @Test
    void allowsTableViewIndexOperations() {
        assertThat(DbStatementGuard.validateDdl("CREATE TABLE t (id BIGINT PRIMARY KEY);"))
                .isEqualTo("CREATE TABLE t (id BIGINT PRIMARY KEY)");
        assertThat(DbStatementGuard.validateDdl("CREATE TEMPORARY TABLE t (id INT)")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl("CREATE UNIQUE INDEX idx ON t (id)")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl("CREATE OR REPLACE VIEW v AS SELECT 1")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl(
                "ALTER TABLE t ADD COLUMN name VARCHAR(50) DEFAULT 'user'")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl("DROP TABLE IF EXISTS t")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl("DROP INDEX idx ON t")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl("TRUNCATE TABLE t")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl("RENAME TABLE a TO b")).isNotEmpty();
        assertThat(DbStatementGuard.validateDdl("DROP TABLE user")).isNotEmpty();
    }

    @Test
    void requiresTableKeywordForTruncate() {
        rejected(() -> DbStatementGuard.validateDdl("TRUNCATE t"));
    }

    @Test
    void rejectsNonTableObjects() {
        rejected(() -> DbStatementGuard.validateDdl("DROP USER bob"));
        rejected(() -> DbStatementGuard.validateDdl("CREATE USER bob IDENTIFIED BY 'x'"));
        rejected(() -> DbStatementGuard.validateDdl("ALTER USER bob IDENTIFIED BY 'x'"));
        rejected(() -> DbStatementGuard.validateDdl("CREATE DATABASE d"));
        rejected(() -> DbStatementGuard.validateDdl("DROP SCHEMA s"));
        rejected(() -> DbStatementGuard.validateDdl("CREATE PROCEDURE p() BEGIN END"));
        rejected(() -> DbStatementGuard.validateDdl("DROP FUNCTION f"));
        rejected(() -> DbStatementGuard.validateDdl("CREATE TRIGGER trg BEFORE INSERT ON t FOR EACH ROW SET @x = 1"));
        rejected(() -> DbStatementGuard.validateDdl("DROP ROLE r"));
        rejected(() -> DbStatementGuard.validateDdl("CREATE EVENT e ON SCHEDULE EVERY 1 DAY DO SELECT 1"));
        rejected(() -> DbStatementGuard.validateDdl("CREATE SERVER s FOREIGN DATA WRAPPER mysql"));
        rejected(() -> DbStatementGuard.validateDdl("CREATE TABLESPACE ts ADD DATAFILE 'x.ibd'"));
    }

    @Test
    void rejectsNonDdlStatements() {
        rejected(() -> DbStatementGuard.validateDdl("SELECT 1"));
        rejected(() -> DbStatementGuard.validateDdl("UPDATE t SET a = 1 WHERE id = 1"));
        rejected(() -> DbStatementGuard.validateDdl("GRANT ALL PRIVILEGES ON *.* TO bob"));
        rejected(() -> DbStatementGuard.validateDdl("SET GLOBAL max_connections = 100"));
        rejected(() -> DbStatementGuard.validateDdl("DROP TABLE t; DROP TABLE u"));
    }

    // ---------- 通用约束 ----------

    @Test
    void rejectsEmptyAndOversizedSql() {
        rejected(() -> DbStatementGuard.validateQuery(null));
        rejected(() -> DbStatementGuard.validateQuery("   "));
        rejected(() -> DbStatementGuard.validateQuery("SELECT '" + "a".repeat(20_000) + "'"));
    }

    @Test
    void rejectsNulCharacter() {
        rejected(() -> DbStatementGuard.validateQuery("SELECT 1\0"));
    }

    @Test
    void rejectsUnclosedComment() {
        rejected(() -> DbStatementGuard.validateQuery("SELECT 1 /* oops"));
    }
}
