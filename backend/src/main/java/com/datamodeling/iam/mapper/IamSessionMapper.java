package com.datamodeling.iam.mapper;

import lombok.Data;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.iam.model.entity.IamSessionEntity;
import org.apache.ibatis.annotations.Param;

public interface IamSessionMapper extends BaseMapper<IamSessionEntity> {

    ActiveSessionUserRow selectActiveUserByToken(@Param("token") String token);

    @Data
    class ActiveSessionUserRow {
        private Long userId;
        private Long tenantId;
        private String username;
        private String displayName;
        private String roleCode;
    }
}
