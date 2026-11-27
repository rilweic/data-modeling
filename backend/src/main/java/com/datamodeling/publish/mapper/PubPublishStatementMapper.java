package com.datamodeling.publish.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.publish.model.entity.PubPublishStatementEntity;
import org.apache.ibatis.annotations.Param;

public interface PubPublishStatementMapper extends BaseMapper<PubPublishStatementEntity> {

    int countLegacyIndexDrops(@Param("tenantId") long tenantId, @Param("planId") long planId);

    int markStatementRunning(@Param("stmtId") long stmtId);
}
