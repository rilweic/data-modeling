<script setup lang="ts">
import { Check, Plus, Promotion, Search, Upload } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import ExcelImportDrawer from '../../components/ExcelImportDrawer.vue'
import PageHeader from '../../components/PageHeader.vue'
import {
  standardsApi,
  type BatchStandardPublishResult,
  type TranslationResult,
  type WordRoot,
} from '../../api/standards'
import { usePermissions } from '../../utils/rbac'

const WORD_ROOT_CATEGORIES = [
  { value: 'COMMON', label: '通用基础', type: 'info' as const },
  { value: 'ENTITY', label: '业务实体', type: 'primary' as const },
  { value: 'TIME_METRIC', label: '时间与度量', type: 'success' as const },
  { value: 'STATUS_TYPE', label: '状态与类型', type: 'warning' as const },
  { value: 'BIZ_DOMAIN', label: '业务专用', type: 'danger' as const },
]

function categoryMeta(cat?: string) {
  return WORD_ROOT_CATEGORIES.find((c) => c.value === (cat || 'COMMON')) ?? WORD_ROOT_CATEGORIES[0]
}

const perms = usePermissions()
const loading = ref(false)
const batchPublishing = ref(false)
const rows = ref<WordRoot[]>([])
const keyword = ref('')
const activeCategory = ref('ALL')
const selectedRows = ref<WordRoot[]>([])

const translateInput = ref('')
const translateResult = ref<TranslationResult | null>(null)

const drawerVisible = ref(false)
const importDrawerVisible = ref(false)
const saving = ref(false)
const form = reactive({
  cnName: '',
  enAbbr: '',
  enFull: '',
  category: 'COMMON',
  status: 'PUBLISHED',
})

const batchResultDialog = reactive({
  visible: false,
  result: null as BatchStandardPublishResult | null,
})

const filteredRows = computed(() => {
  if (activeCategory.value === 'ALL') return rows.value
  return rows.value.filter((r) => (r.category || 'COMMON') === activeCategory.value)
})

const categoryCounts = computed(() => {
  const counts: Record<string, number> = { ALL: rows.value.length }
  for (const c of WORD_ROOT_CATEGORIES) counts[c.value] = 0
  for (const r of rows.value) {
    const k = r.category || 'COMMON'
    counts[k] = (counts[k] ?? 0) + 1
  }
  return counts
})

async function load() {
  loading.value = true
  try {
    rows.value = await standardsApi.listWordRoots(keyword.value)
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function openCreate() {
  Object.assign(form, {
    cnName: '',
    enAbbr: '',
    enFull: '',
    category: activeCategory.value === 'ALL' ? 'COMMON' : activeCategory.value,
    status: 'PUBLISHED',
  })
  drawerVisible.value = true
}

async function handleTranslate() {
  if (!translateInput.value.trim()) {
    ElMessage.warning('请输入需要翻译的中文业务词组')
    return
  }
  try {
    translateResult.value = await standardsApi.translatePhrase(translateInput.value)
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function submit() {
  if (!form.cnName.trim() || !form.enAbbr.trim() || !form.enFull.trim()) {
    ElMessage.warning('请完整填写中文词根、英文简称和英文全称')
    return
  }
  saving.value = true
  try {
    await standardsApi.createWordRoot(form)
    ElMessage.success('词根已保存')
    drawerVisible.value = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

async function publishSingle(row: WordRoot) {
  try {
    await standardsApi.updateWordRootStatus(row.id, 'PUBLISHED')
    ElMessage.success(`词根「${row.cnName}」已发布`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function handleBatchPublish() {
  if (!selectedRows.value.length) return
  try {
    await ElMessageBox.confirm(
      `确认批量发布选中的 ${selectedRows.value.length} 个词根？（已发布的词根会自动跳过）`,
      '批量发布词根',
      { type: 'info', confirmButtonText: '确认发布', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  batchPublishing.value = true
  try {
    const res = await standardsApi.batchPublishWordRoots(selectedRows.value.map((r) => r.id))
    if (res.failedCount === 0) {
      ElMessage.success(`批量发布完成：成功 ${res.succeededCount} 个，跳过 ${res.skippedCount} 个`)
    } else {
      batchResultDialog.result = res
      batchResultDialog.visible = true
    }
    selectedRows.value = []
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    batchPublishing.value = false
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="词根库" description="维护统一中英文业务词根与轻量分类标签，支持字段中文名自动分词翻译、Excel 导入与批量发布">
      <template v-if="perms.canManageStandards.value">
        <el-button
          v-if="selectedRows.length > 0"
          type="success"
          :icon="Promotion"
          :loading="batchPublishing"
          @click="handleBatchPublish"
        >
          批量发布 ({{ selectedRows.length }})
        </el-button>
        <el-button :icon="Upload" @click="importDrawerVisible = true">Excel 导入</el-button>
        <el-button type="primary" :icon="Plus" @click="openCreate">新建词根</el-button>
      </template>
    </PageHeader>

    <div class="translator-box">
      <span class="translator-label">分词翻译试算</span>
      <el-input
        v-model="translateInput"
        placeholder="输入中文业务词组，例如：项目任务预算金额"
        style="width: 300px"
        clearable
        @keyup.enter="handleTranslate"
      />
      <el-button @click="handleTranslate">翻译</el-button>
      <template v-if="translateResult">
        <code class="result-code">{{ translateResult.enName || '(无命中词根)' }}</code>
        <el-tag v-if="translateResult.unmatchedSegments.length" type="warning" effect="light">
          未命中：{{ translateResult.unmatchedSegments.join('、') }}
        </el-tag>
        <el-tag v-else-if="translateResult.enName" type="success" effect="light">全部命中词根库</el-tag>
      </template>
    </div>

    <div class="toolbar">
      <div class="cat-pills">
        <button
          type="button"
          class="cat-pill"
          :class="{ active: activeCategory === 'ALL' }"
          @click="activeCategory = 'ALL'"
        >
          全部 <span class="cat-cnt">{{ categoryCounts.ALL }}</span>
        </button>
        <button
          v-for="c in WORD_ROOT_CATEGORIES"
          :key="c.value"
          type="button"
          class="cat-pill"
          :class="{ active: activeCategory === c.value }"
          @click="activeCategory = c.value"
        >
          {{ c.label }} <span class="cat-cnt">{{ categoryCounts[c.value] ?? 0 }}</span>
        </button>
      </div>
      <el-input
        v-model="keyword"
        placeholder="搜索中文词根 / 英文简称 / 英文全称"
        :prefix-icon="Search"
        clearable
        style="width: 260px"
        @change="load"
      />
    </div>

    <el-table v-loading="loading" :data="filteredRows" @selection-change="(val: WordRoot[]) => (selectedRows = val)">
      <el-table-column v-if="perms.canManageStandards.value" type="selection" width="46" />
      <el-table-column prop="cnName" label="中文词根" min-width="150" />
      <el-table-column prop="enAbbr" label="英文简称" width="160">
        <template #default="{ row }"><code>{{ row.enAbbr }}</code></template>
      </el-table-column>
      <el-table-column prop="enFull" label="英文全称" min-width="180" />
      <el-table-column label="词根分类" width="130">
        <template #default="{ row }">
          <el-tag :type="categoryMeta(row.category).type" size="small" effect="light">
            {{ categoryMeta(row.category).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="status" label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'PUBLISHED' ? 'success' : 'warning'" effect="light">
            {{ row.status === 'PUBLISHED' ? '已发布' : row.status === 'DRAFT' ? '草稿' : row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="perms.canManageStandards.value" label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status !== 'PUBLISHED' && row.status !== 'DEPRECATED'"
            link
            type="success"
            @click="publishSingle(row)"
          >
            发布
          </el-button>
          <span v-else style="font-size: 12px; color: var(--el-text-color-secondary)">-</span>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="drawerVisible" title="新建词根" width="460px" :close-on-click-modal="false" destroy-on-close>
      <el-form :model="form" label-width="88px">
        <el-form-item label="中文词根" required>
          <el-input v-model="form.cnName" placeholder="如：订单" />
        </el-form-item>
        <el-form-item label="英文简称" required>
          <el-input v-model="form.enAbbr" placeholder="如：ord（自动转小写）" />
        </el-form-item>
        <el-form-item label="英文全称" required>
          <el-input v-model="form.enFull" placeholder="如：order" />
        </el-form-item>
        <el-form-item label="词根分类">
          <el-select v-model="form.category" style="width: 100%">
            <el-option v-for="c in WORD_ROOT_CATEGORIES" :key="c.value" :label="c.label" :value="c.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="初始状态">
          <el-radio-group v-model="form.status">
            <el-radio value="PUBLISHED">直接发布</el-radio>
            <el-radio value="DRAFT">保存草稿（稍后批量发布）</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchResultDialog.visible" title="词根批量发布结果" width="600px" destroy-on-close>
      <template v-if="batchResultDialog.result">
        <div style="display: flex; gap: 8px; margin-bottom: 12px">
          <el-tag type="info">共处理 {{ batchResultDialog.result.totalRequested }}</el-tag>
          <el-tag type="success">成功 {{ batchResultDialog.result.succeededCount }}</el-tag>
          <el-tag type="warning">跳过 {{ batchResultDialog.result.skippedCount }}</el-tag>
          <el-tag type="danger">失败 {{ batchResultDialog.result.failedCount }}</el-tag>
        </div>
        <el-table :data="batchResultDialog.result.items" size="small" border max-height="320">
          <el-table-column prop="code" label="英文简称" width="120" />
          <el-table-column prop="name" label="中文词根" width="120" />
          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <el-tag :type="row.outcome === 'SUCCEEDED' ? 'success' : row.outcome === 'SKIPPED' ? 'warning' : 'danger'" size="small">
                {{ row.outcome === 'SUCCEEDED' ? '成功' : row.outcome === 'SKIPPED' ? '跳过' : '失败' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="message" label="说明" />
        </el-table>
      </template>
      <template #footer>
        <el-button type="primary" :icon="Check" @click="batchResultDialog.visible = false">知道了</el-button>
      </template>
    </el-dialog>

    <ExcelImportDrawer
      v-model="importDrawerVisible"
      title="批量导入词根（Excel）"
      description="按英文简称（自动转小写）唯一匹配，支持下载标准 .xlsx 模板后批量维护导入。"
      conflict-label="同简称处理"
      :download-template="standardsApi.downloadWordRootTemplate"
      :do-import="(file, strategy) => standardsApi.importWordRoots(file, strategy)"
      @imported="load"
    />
  </el-card>
</template>

<style scoped>
.translator-box {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 12px 16px;
  margin-bottom: 14px;
  background: #fafafa;
  border: 1px solid #f0f0f0;
  border-radius: 6px;
}

.translator-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
  font-weight: 500;
}

.result-code {
  font-size: 13px;
  color: #1677ff;
  background: #e6f4ff;
  padding: 3px 8px;
  border-radius: 4px;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.cat-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.cat-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 11px;
  border-radius: 6px;
  border: 1px solid #e6eaf2;
  background: #fff;
  color: var(--el-text-color-regular);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}

.cat-pill:hover {
  border-color: #b3d4ff;
  color: #1677ff;
}

.cat-pill.active {
  background: #eff6ff;
  border-color: #1677ff;
  color: #1677ff;
  font-weight: 600;
}

.cat-cnt {
  padding: 0 6px;
  border-radius: 10px;
  background: #f0f2f5;
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.cat-pill.active .cat-cnt {
  background: #dbeafe;
  color: #1677ff;
}
</style>
