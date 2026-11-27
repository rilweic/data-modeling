package com.datamodeling.publish.service;

import com.datamodeling.common.GlobalExceptionHandler.DomainException;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector;
import com.datamodeling.engine.mysql.Mysql8JdbcIntrospector.IntrospectResult;
import com.datamodeling.engine.spi.EngineDialect.IntrospectState;
import com.datamodeling.iam.service.EnvironmentService.DatasourceWithSecret;
import org.springframework.http.HttpStatus;

record FrozenMysqlTarget(String database, String table) {
    static FrozenMysqlTarget parse(String key) {
        if (key != null && key.startsWith("mysql://")) {
            String[] parts = key.substring("mysql://".length()).split("/", -1);
            if (parts.length == 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
                return new FrozenMysqlTarget(parts[0], parts[1]);
            }
        }
        throw new DomainException(HttpStatus.INTERNAL_SERVER_ERROR, "无法解析冻结目标标识: " + key);
    }

    IntrospectResult introspect(Mysql8JdbcIntrospector introspector, DatasourceWithSecret datasource,
                                long expectedInstanceId) {
        if (datasource.physicalInstanceId() != expectedInstanceId) {
            return new IntrospectResult(IntrospectState.INTROSPECTION_UNKNOWN, null, null, "部署数据源的物理实例已变化");
        }
        return introspector.introspectTable(datasource.host(), datasource.port(), datasource.username(),
                datasource.password(), database, table, datasource.caseSensitivityMode());
    }
}
