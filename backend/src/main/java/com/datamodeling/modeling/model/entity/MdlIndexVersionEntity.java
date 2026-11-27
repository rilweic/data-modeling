package com.datamodeling.modeling.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("mdl_index_version")
public class MdlIndexVersionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long tenantId;
    private Long modelTableVersionId;
    private Integer idxOrder;
    private String indexName;
    private Boolean uniqueFlag;
    private String columnsJson;
    private String comment;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getModelTableVersionId() { return modelTableVersionId; }
    public void setModelTableVersionId(Long modelTableVersionId) { this.modelTableVersionId = modelTableVersionId; }
    public Integer getIdxOrder() { return idxOrder; }
    public void setIdxOrder(Integer idxOrder) { this.idxOrder = idxOrder; }
    public String getIndexName() { return indexName; }
    public void setIndexName(String indexName) { this.indexName = indexName; }
    public Boolean getUniqueFlag() { return uniqueFlag; }
    public void setUniqueFlag(Boolean uniqueFlag) { this.uniqueFlag = uniqueFlag; }
    public String getColumnsJson() { return columnsJson; }
    public void setColumnsJson(String columnsJson) { this.columnsJson = columnsJson; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
