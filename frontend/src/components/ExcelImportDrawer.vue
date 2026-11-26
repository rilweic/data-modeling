<script setup lang="ts">
import { Download, UploadFilled } from '@element-plus/icons-vue'
import { ElMessage, type UploadFile, type UploadInstance } from 'element-plus'
import { ref, watch } from 'vue'
import type { ExcelImportResult } from '../api/standards'

const props = defineProps<{
  modelValue: boolean
  title: string
  description: string
  conflictLabel: string
  showAutoPublish?: boolean
  downloadTemplate: () => Promise<void>
  doImport: (file: File, conflictStrategy: 'SKIP' | 'OVERWRITE', autoPublish: boolean) => Promise<ExcelImportResult>
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (e: 'imported', result: ExcelImportResult): void
}>()

const uploadRef = ref<UploadInstance>()
const selectedFile = ref<File | null>(null)
const conflictStrategy = ref<'SKIP' | 'OVERWRITE'>('SKIP')
const autoPublish = ref(false)
const downloading = ref(false)
const importing = ref(false)
const result = ref<ExcelImportResult | null>(null)

watch(
  () => props.modelValue,
  (visible) => {
    if (visible) {
      selectedFile.value = null
      result.value = null
      uploadRef.value?.clearFiles()
    }
  }
)

function handleFileChange(file: UploadFile) {
  selectedFile.value = file.raw ?? null
  result.value = null
}

function handleExceed(files: File[]) {
  uploadRef.value?.clearFiles()
  const next = files[0]
  if (next) {
    selectedFile.value = next
    result.value = null
  }
}

function handleRemove() {
  selectedFile.value = null
}

async function handleDownloadTemplate() {
  downloading.value = true
  try {
    await props.downloadTemplate()
  } catch (e: any) {
    ElMessage.error(e.message || '下载模板失败')
  } finally {
    downloading.value = false
  }
}

async function handleSubmit() {
  if (!selectedFile.value) {
    ElMessage.warning('请先选择需要导入的 Excel 文件（.xlsx / .xls）')
    return
  }
  importing.value = true
  try {
    const res = await props.doImport(selectedFile.value, conflictStrategy.value, autoPublish.value)
    result.value = res
    if (res.failedCount === 0) {
      ElMessage.success(`导入完成：新增 ${res.createdCount} 条，更新 ${res.updatedCount} 条，跳过 ${res.skippedCount} 条`)
    } else {
      ElMessage.warning(
        `部分导入完成：新增 ${res.createdCount}、更新 ${res.updatedCount}、跳过 ${res.skippedCount}，失败 ${res.failedCount} 条`
      )
    }
    if (res.createdCount > 0 || res.updatedCount > 0) {
      emit('imported', res)
    }
  } catch (e: any) {
    ElMessage.error(e.message || 'Excel 导入失败')
  } finally {
    importing.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="title"
    width="640px"
    :close-on-click-modal="false"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="import-body">
      <el-alert :title="description" type="info" :closable="false" show-icon class="import-alert" />

      <div class="step-card">
        <div class="step-header">
          <span class="step-badge">1</span>
          <span class="step-title">下载标准 Excel 模板</span>
        </div>
        <div class="step-content">
          <span class="step-hint">模板包含标准表头、示例数据以及填写说明（含当前租户可用编码清单）。</span>
          <el-button :icon="Download" :loading="downloading" @click="handleDownloadTemplate">
            下载 .xlsx 模板
          </el-button>
        </div>
      </div>

      <div class="step-card">
        <div class="step-header">
          <span class="step-badge">2</span>
          <span class="step-title">配置导入规则</span>
        </div>
        <el-form label-width="116px" class="rule-form">
          <el-form-item :label="conflictLabel">
            <el-radio-group v-model="conflictStrategy">
              <el-radio value="SKIP">跳过已存在</el-radio>
              <el-radio value="OVERWRITE">覆盖更新</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item v-if="showAutoPublish" label="发布策略">
            <div class="publish-opt">
              <el-switch v-model="autoPublish" />
              <span class="opt-desc">
                {{ autoPublish ? '导入后自动发布为新的不可变版本' : '仅保存为草稿，核对后再手动发布（推荐）' }}
              </span>
            </div>
          </el-form-item>
        </el-form>
      </div>

      <div class="step-card">
        <div class="step-header">
          <span class="step-badge">3</span>
          <span class="step-title">上传 Excel 文件</span>
        </div>
        <el-upload
          ref="uploadRef"
          drag
          action="#"
          :auto-upload="false"
          :limit="1"
          accept=".xlsx,.xls"
          :on-change="handleFileChange"
          :on-exceed="handleExceed"
          :on-remove="handleRemove"
        >
          <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
          <div class="el-upload__text">将 .xlsx / .xls 文件拖到此处，或 <em>点击选择文件</em></div>
          <template #tip>
            <div class="el-upload__tip">单次最多支持 5000 行，文件大小不超过 10MB</div>
          </template>
        </el-upload>
      </div>

      <div v-if="result" class="result-panel">
        <div class="result-title">导入结果汇总</div>
        <div class="result-stats">
          <el-tag type="info" effect="light">共解析 {{ result.totalRows }} 行</el-tag>
          <el-tag type="success" effect="light">新增 {{ result.createdCount }}</el-tag>
          <el-tag type="primary" effect="light">更新 {{ result.updatedCount }}</el-tag>
          <el-tag type="warning" effect="light">跳过 {{ result.skippedCount }}</el-tag>
          <el-tag :type="result.failedCount > 0 ? 'danger' : 'info'" effect="light">
            失败 {{ result.failedCount }}
          </el-tag>
        </div>
        <el-table
          v-if="result.errors.length"
          :data="result.errors"
          size="small"
          border
          max-height="240"
          style="margin-top: 12px"
        >
          <el-table-column prop="rowNo" label="行号" width="70" />
          <el-table-column prop="identifier" label="标识" width="140">
            <template #default="{ row }"><code>{{ row.identifier }}</code></template>
          </el-table-column>
          <el-table-column prop="message" label="失败原因" min-width="200" />
        </el-table>
      </div>
    </div>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">关闭</el-button>
      <el-button type="primary" :loading="importing" :disabled="!selectedFile" @click="handleSubmit">
        开始导入
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.import-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.import-alert {
  margin-bottom: 2px;
}

.step-card {
  border: 1px solid #e6ebf2;
  border-radius: 8px;
  padding: 14px 16px;
  background: #fafcff;
}

.step-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.step-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: #3b6ef5;
  color: #fff;
  font-size: 12px;
  font-weight: 600;
}

.step-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.step-content {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.step-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  flex: 1;
}

.rule-form :deep(.el-form-item) {
  margin-bottom: 8px;
}

.rule-form :deep(.el-form-item:last-child) {
  margin-bottom: 0;
}

.publish-opt {
  display: flex;
  align-items: center;
  gap: 10px;
}

.opt-desc {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.result-panel {
  border: 1px solid #e6ebf2;
  border-radius: 8px;
  padding: 14px 16px;
  background: #fff;
}

.result-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 10px;
}

.result-stats {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
