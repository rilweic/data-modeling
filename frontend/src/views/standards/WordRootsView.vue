<script setup lang="ts">
import { Plus, Search, Upload } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import ExcelImportDrawer from '../../components/ExcelImportDrawer.vue'
import PageHeader from '../../components/PageHeader.vue'
import { standardsApi, type TranslationResult, type WordRoot } from '../../api/standards'
import { usePermissions } from '../../utils/rbac'

const perms = usePermissions()
const loading = ref(false)
const rows = ref<WordRoot[]>([])
const keyword = ref('')

const translateInput = ref('')
const translateResult = ref<TranslationResult | null>(null)

const drawerVisible = ref(false)
const importDrawerVisible = ref(false)
const saving = ref(false)
const form = reactive({ cnName: '', enAbbr: '', enFull: '' })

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
  Object.assign(form, { cnName: '', enAbbr: '', enFull: '' })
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

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="词根库" description="维护统一中英文业务词根，支持字段中文名自动分词翻译与 Excel 批量导入">
      <template v-if="perms.canManageStandards.value">
        <el-button :icon="Upload" @click="importDrawerVisible = true">Excel 导入</el-button>
        <el-button type="primary" :icon="Plus" @click="openCreate">新建词根</el-button>
      </template>
    </PageHeader>

    <div class="translator-box">
      <span class="translator-label">分词翻译试算</span>
      <el-input
        v-model="translateInput"
        placeholder="输入中文业务词组，例如：交易订单创建时间"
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
      <div class="toolbar-filters">
        <el-input
          v-model="keyword"
          placeholder="搜索中文词根 / 英文简称 / 英文全称"
          :prefix-icon="Search"
          clearable
          style="width: 280px"
          @change="load"
        />
      </div>
    </div>

    <el-table v-loading="loading" :data="rows">
      <el-table-column prop="cnName" label="中文词根" min-width="160" />
      <el-table-column prop="enAbbr" label="英文简称" width="180">
        <template #default="{ row }"><code>{{ row.enAbbr }}</code></template>
      </el-table-column>
      <el-table-column prop="enFull" label="英文全称" min-width="200" />
      <el-table-column prop="status" label="状态" width="120">
        <template #default="{ row }">
          <el-tag :type="row.status === 'PUBLISHED' ? 'success' : 'info'" effect="light">
            {{ row.status === 'PUBLISHED' ? '已发布' : row.status }}
          </el-tag>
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
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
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
  margin-bottom: 16px;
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
}
</style>
