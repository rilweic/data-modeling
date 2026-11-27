package com.datamodeling.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.datamodeling.iam.model.entity.IamSessionEntity;
import org.apache.ibatis.annotations.Param;

public interface IamSessionMapper extends BaseMapper<IamSessionEntity> {

    ActiveSessionUserRow selectActiveUserByToken(@Param("token") String token);

    class ActiveSessionUserRow {
        private Long userId;
        private Long tenantId;
        private String username;
        private String displayName;
        private String roleCode;

        public Long getUserId() { return userId; }
        public void setUserId(Long userId) { this.userId = userId; }
        public Long getTenantId() { return tenantId; }
        public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getDisplayName() { return displayName; }
        public void setDisplayName(String displayName) { this.displayName = displayName; }
        public String getRoleCode() { return roleCode; }
        public void setRoleCode(String roleCode) { this.roleCode = roleCode; }
    }
}
