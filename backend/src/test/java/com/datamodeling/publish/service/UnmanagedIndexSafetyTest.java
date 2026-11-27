package com.datamodeling.publish.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.common.RequestContext;
import com.datamodeling.common.RoleGuard;
import com.datamodeling.common.SecretCipher;
import com.datamodeling.engine.mysql.Mysql8Dialect;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.CanonicalTableSchema;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalColumn;
import com.datamodeling.engine.spi.CanonicalTableSchema.CanonicalIndex;
import com.datamodeling.engine.spi.CanonicalTableSchema.DefaultKind;
import com.datamodeling.engine.spi.CanonicalTableSchema.IndexColumn;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UnmanagedIndexSafetyTest {

    @Test
    void managedBTreeSecondaryIndexesAreAllowedWhileFulltextAndFunctionalRemainBlocked() {
        var btreeSchema = new CanonicalTableSchema("orders", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(), List.of("id"),
                List.of(new CanonicalIndex("uk_order", true, List.of(new IndexColumn("id", null)))), null, null);
        var btreeLive = new IntrospectResult(IntrospectState.EXISTS, btreeSchema, "hash", null, List.of());
        PublishAndAuditService.ensureNoUnmanagedIndexes(btreeLive);

        var schema = new CanonicalTableSchema("articles", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(), List.of("id"), List.of(), null, null);
        var unmanagedLive = new IntrospectResult(IntrospectState.EXISTS, schema, "hash", null,
                List.of("ft_content (FULLTEXT)", "idx_lower_title (FUNCTIONAL)"));
        assertThatThrownBy(() -> PublishAndAuditService.ensureNoUnmanagedIndexes(unmanagedLive))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("ft_content (FULLTEXT)");
    }

    @Test
    void varcharDefaultStartingWithCurrentTimestampStaysLiteral() {
        Mysql8Dialect dialect = new Mysql8Dialect();
        CanonicalColumn col = dialect.canonicalizeRawColumn(
                "label", "varchar(64)", false, "CURRENT_TIMESTAMP_TAG", "",
                "utf8mb4", "utf8mb4_0900_ai_ci", "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);
        assertThat(col.defaultKind()).isEqualTo(DefaultKind.LITERAL);
        assertThat(col.defaultValue()).isEqualTo("CURRENT_TIMESTAMP_TAG");
    }

    @Test
    void textLiteralDefaultIsRejectedByMysql8Dialect() {
        Mysql8Dialect dialect = new Mysql8Dialect();
        CanonicalColumn textCol = new CanonicalColumn(
                "memo", "text", false, true, DefaultKind.LITERAL, "abc",
                false, false, null, null, "", 1);
        CanonicalTableSchema target = new CanonicalTableSchema(
                "t_text", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(textCol), List.of(), List.of(), null, null);
        assertThatThrownBy(() -> dialect.planDiff("dw_dev", null, target))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持");
    }

    @Test
    void tableCollationMismatchThrowsExplicitErrorInsteadOfEmptyPlan() {
        Mysql8Dialect dialect = new Mysql8Dialect();
        CanonicalColumn id = new CanonicalColumn(
                "id", "bigint", false, false, DefaultKind.NONE, null,
                true, false, null, null, "", 1);
        CanonicalTableSchema live = new CanonicalTableSchema(
                "t_col", "InnoDB", "utf8mb4", "utf8mb4_general_ci", "",
                List.of(id), List.of("id"), List.of(), 10L, 1024L);
        CanonicalTableSchema target = new CanonicalTableSchema(
                "t_col", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(id), List.of("id"), List.of(), null, null);
        assertThatThrownBy(() -> dialect.planDiff("dw_dev", live, target))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("排序规则");
    }

    @Test
    void secretCipherRejectsFallbackInStrictModeAndSupportsKeyRotation() {
        String devKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
        String prodKey = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVowMTIzNDU=";
        String weakZeroKey = java.util.Base64.getEncoder().encodeToString(new byte[32]);

        assertThatThrownBy(() -> new SecretCipher(devKey, "", "v1", true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("内置默认");

        assertThatThrownBy(() -> new SecretCipher(weakZeroKey, "", "v1", true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("熵值过低");

        assertThat(com.datamodeling.common.QueryBounds.clampPage(null)).isEqualTo(1);
        assertThat(com.datamodeling.common.QueryBounds.clampPage(-3)).isEqualTo(1);
        assertThat(com.datamodeling.common.QueryBounds.clampSize(500, 50, 200)).isEqualTo(200);
        assertThat(com.datamodeling.common.QueryBounds.clampSize(null, 50, 200)).isEqualTo(50);

        // AuthService production fail-fast when no active admin exists and DM_INIT_ADMIN_PASSWORD is missing or weak
        com.datamodeling.iam.mapper.IamUserMapper userMapper = org.mockito.Mockito.mock(com.datamodeling.iam.mapper.IamUserMapper.class);
        com.datamodeling.iam.mapper.IamSessionMapper sessionMapper = org.mockito.Mockito.mock(com.datamodeling.iam.mapper.IamSessionMapper.class);
        org.mockito.Mockito.when(userMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(0L);
        assertThatThrownBy(() -> new com.datamodeling.iam.service.AuthService(userMapper, sessionMapper, "").seedDefaultAdmin())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DM_INIT_ADMIN_PASSWORD");
        assertThatThrownBy(() -> new com.datamodeling.iam.service.AuthService(userMapper, sessionMapper, "short123").seedDefaultAdmin())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("12 位");

        SecretCipher oldCipher = new SecretCipher(devKey, "", "v1", false);
        String oldEncrypted = oldCipher.encrypt("s3cr3t-pwd");

        SecretCipher rotatedCipher = new SecretCipher(prodKey, devKey, "v2", true);
        assertThat(rotatedCipher.decrypt(oldEncrypted)).isEqualTo("s3cr3t-pwd");
        String newEncrypted = rotatedCipher.encrypt("new-pwd");
        assertThat(rotatedCipher.decrypt(newEncrypted)).isEqualTo("new-pwd");
    }

    @Test
    void roleGuardEnforcesMatchingWorkspaceBoundary() {
        RequestContext ws1Ctx = new RequestContext(1L, 1L, "alice", RoleGuard.WORKSPACE_ADMIN);
        RoleGuard.requireMatchingWorkspace(ws1Ctx, null);
        RoleGuard.requireMatchingWorkspace(ws1Ctx, 1L);
        assertThatThrownBy(() -> RoleGuard.requireMatchingWorkspace(ws1Ctx, 2L))
                .isInstanceOf(DomainException.class)
                .hasMessageContaining("不一致");
    }

    @Test
    void parsesFrozenTargetKeyForQuarantineClear() {
        FrozenMysqlTarget target = FrozenMysqlTarget.parse("mysql://dw_prod/old_order_tbl");
        assertThat(target).isEqualTo(new FrozenMysqlTarget("dw_prod", "old_order_tbl"));
    }

    @Test
    void detectsCommentPrefixedAndMultilineActiveDdlOnTable() {
        assertThat(com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.isDdlStatementOnTable(
                "/* change-123 */ ALTER TABLE `orders` ADD COLUMN x INT", "orders")).isTrue();
        assertThat(com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.isDdlStatementOnTable(
                "-- ticket 456\nALTER\nTABLE orders DROP COLUMN y", "orders")).isTrue();
        assertThat(com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.isDdlStatementOnTable(
                "# hotfix\nCREATE INDEX idx_a ON orders(a)", "orders")).isTrue();
        assertThat(com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.isDdlStatementOnTable(
                "/* read */ SELECT * FROM orders", "orders")).isFalse();
        assertThat(com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.isActiveDdlSession(
                "Waiting for table metadata lock", "SELECT * FROM orders", "orders")).isTrue();
    }

    @Test
    void mysql8DialectEmitsFspOnUpdateCurrentTimestampAndEscalatesLargeTableNonNullAdd() {
        Mysql8Dialect dialect = new Mysql8Dialect();
        CanonicalColumn tsCol = dialect.canonicalizeRawColumn(
                "updated_at", "datetime(3)", false, "CURRENT_TIMESTAMP(3)",
                "DEFAULT_GENERATED ON UPDATE CURRENT_TIMESTAMP",
                null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "更新时间", 1);
        CanonicalTableSchema targetCreate = new CanonicalTableSchema(
                "t_ts", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(tsCol), List.of(), List.of(), null, null);
        var createPlan = dialect.planDiff("dw_dev", null, targetCreate);
        assertThat(createPlan.statements().get(0).ddlSql())
                .contains("ON UPDATE CURRENT_TIMESTAMP(3)");

        CanonicalColumn idCol = dialect.canonicalizeRawColumn(
                "id", "bigint", false, null, "", null, null, "utf8mb4", "utf8mb4_0900_ai_ci", "", 1);
        CanonicalColumn reqCol = dialect.canonicalizeRawColumn(
                "biz_code", "varchar(32)", false, null, "", "utf8mb4", "utf8mb4_0900_ai_ci",
                "utf8mb4", "utf8mb4_0900_ai_ci", "", 2);
        CanonicalTableSchema liveLarge = new CanonicalTableSchema(
                "t_big", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(idCol), List.of("id"), List.of(), 10_000_000L, 1024L * 1024L);
        CanonicalTableSchema targetLarge = new CanonicalTableSchema(
                "t_big", "InnoDB", "utf8mb4", "utf8mb4_0900_ai_ci", "",
                List.of(idCol, reqCol), List.of("id"), List.of(), null, null);
        var addPlan = dialect.planDiff("dw_dev", liveLarge, targetLarge);
        assertThat(addPlan.statements()).singleElement()
                .satisfies(st -> assertThat(st.runtimeImpact())
                        .isEqualTo(com.datamodeling.engine.spi.EngineDialect.RuntimeImpact.HIGH_LOCK_OR_REBUILD));
    }
}
