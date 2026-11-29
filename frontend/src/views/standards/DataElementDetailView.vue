<script setup lang="ts">
import { ArrowLeft, Check, Edit } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { modelingApi, type SubjectAreaView } from '../../api/modeling'
import {
  standardsApi,
  type Classification,
  type CodeSetSummary,
  type DataElementDraftView,
  type DataElementSummary,
  type DataElementVersionSnapshot,
  type ImpactedModelColumn,
  type TranslationResult,
} from '../../api/standards'
import PageHeader, { type HeaderCrumb } from '../../components/PageHeader.vue'
import SubjectAreaTreeSelect from '../../components/SubjectAreaTreeSelect.vue'
import WordRootTranslateHelper from '../../components/WordRootTranslateHelper.vue'
import { usePermissions } from '../../utils/rbac'

const route = useRoute()
const router = useRouter()
const perms = usePermissions()

const logicalTypes = ['STRING', 'TEXT', 'INT', 'BIGINT', 'DECIMAL', 'DOUBLE', 'BOOLEAN', 'DATE', 'DATETIME', 'TIMESTAMP', 'JSON']
const elementId = computed(() => Number(route.params.id))

const loading = ref(false)
const publishing = ref(false)
const upgrading = ref(false)
const activeTab = ref<'overview' | 'versions' | 'impact'>('overview')

const summary = ref<DataElementSummary | null>(null)
const draft = ref<DataElementDraftView | null>(null)
const versions = ref<DataElementVersionSnapshot[]>([])
const impacted = ref<ImpactedModelColumn[]>([])
const classifications = ref<Classification[]>([])
const codeSets = ref<CodeSetSummary[]>([])
const subjectAreas = ref<SubjectAreaView[]>([])

const editDrawerVisible = ref(false)
const saving = ref(false)
const translateResult = ref<TranslationResult | null>(null)
const form = reactive({
  code: '',
  subjectAreaId: null as number | null,
  cnName: '',
  enName: '',
  logicalType: 'STRING',
  lengthVal: 64 as number | null,
  scaleVal: null as number | null,
  nullableDefault: true,
  defaultValue: '',
  codeSetId: null as number | null,
  classificationId: null as number | null,
  changeSummary: '',
  lockVersion: 1,
})

const latest = computed(() => versions.value[0] ?? null)

const subjectAreaPathMap = computed(() => {
  const byId = new Map<number, SubjectAreaView>()
  for (const sa of subjectAreas.value) byId.set(sa.id, sa)
  const paths = new Map<number, string>()
  for (const sa of subjectAreas.value) {
    const parts: string[] = []
    const visited = new Set<number>()
    let cur: SubjectAreaView | undefined = sa
    while (cur && !visited.has(cur.id)) {
      visited.add(cur.id)
      parts.unshift(cur.name)
      cur = cur.parentId ? byId.get(cur.parentId) : undefined
    }
    paths.set(sa.id, parts.join(' / '))
  }
  return paths
})

function subjectAreaLabel(id: number | null) {
  if (!id) return '未归属域'
  return subjectAreaPathMap.value.get(id) ?? `#${id}`
}

function className(id: number | null) {
  if (!id) return '-'
  const found = classifications.value.find((c) => c.id === id)
  return found ? `${found.name} (L${found.securityLevel})` : `#${id}`
}

function codeSetName(id: number | null, ver: number | null) {
  if (!id) return '无'
  const found = codeSets.value.find((c) => c.id === id)
  return `${found ? found.name : `#${id}`}${ver ? ` v${ver}` : ''}`
}

function formatType(logicalType: string, lengthVal: number | null, scaleVal: number | null) {
  if (!lengthVal) return logicalType
  return scaleVal !== null && scaleVal !== undefined ? `${logicalType}(${lengthVal},${scaleVal})` : `${logicalType}(${lengthVal})`
}

function formatTime(ts?: string | null) {
  return ts ? ts.replace('T', ' ').slice(0, 16) : '-'
}

function upgradeTierLabel(tier: ImpactedModelColumn['upgradeTier']) {
  if (tier === 'METADATA_LOSSLESS') return { text: '元数据无损', type: 'success' as const }
  if (tier === 'COMPATIBLE_WIDEN') return { text: '兼容扩宽', type: 'warning' as const }
  return { text: '破坏性变更(需人工)', type: 'danger' as const }
}

const crumbs = computed<HeaderCrumb[]>(() => {
  const list: HeaderCrumb[] = [{ label: '数据元', clickable: true }]
  if (draft.value?.subjectAreaId) {
    list.push({ label: subjectAreaLabel(draft.value.subjectAreaId) })
  }
  list.push({ label: draft.value ? `${draft.value.cnName} (${draft.value.code})` : `数据元 #${elementId.value}` })
  return list
})

const diffRows = computed(() => {
  if (!draft.value) return []
  const d = draft.value
  const l = latest.value
  return [
    { field: '中文名', before: l ? l.cnName : '（首次发布）', after: d.cnName, changed: !l || l.cnName !== d.cnName },
    { field: '标准英文名', before: l ? l.enName : '-', after: d.enName, changed: !l || l.enName !== d.enName },
    {
      field: '逻辑类型与精度',
      before: l ? formatType(l.logicalType, l.lengthVal, l.scaleVal) : '-',
      after: formatType(d.logicalType, d.lengthVal, d.scaleVal),
      changed: !l || l.logicalType !== d.logicalType || l.lengthVal !== d.lengthVal || l.scaleVal !== d.scaleVal,
    },
    {
      field: '默认可空',
      before: l ? (l.nullableDefault ? '可空' : '非空') : '-',
      after: d.nullableDefault ? '可空' : '非空',
      changed: !l || l.nullableDefault !== d.nullableDefault,
    },
    {
      field: '关联码表',
      before: l ? codeSetName(l.codeSetId, l.codeSetVersion) : '-',
      after: codeSetName(d.codeSetId, d.codeSetVersion),
      changed: !l || l.codeSetId !== d.codeSetId || l.codeSetVersion !== d.codeSetVersion,
    },
    {
      field: '安全分类分级',
      before: l ? className(l.classificationId) : '-',
      after: className(d.classificationId),
      changed: !l || l.classificationId !== d.classificationId,
    },
    {
      field: '所属主题域',
      before: l ? subjectAreaLabel(l.subjectAreaId) : '-',
      after: subjectAreaLabel(d.subjectAreaId),
      changed: !l || l.subjectAreaId !== d.subjectAreaId,
    },
  ]
})

const safeUpgradeTableIds = computed(() =>
  Array.from(
    new Set(
      impacted.value
        .filter((r) => r.pinnedVersion < r.latestVersion && r.upgradeTier !== 'BREAKING_MANUAL_ONLY')
        .map((r) => r.modelTableId)
    )
  )
)

async function load() {
  if (!elementId.value || Number.isNaN(elementId.value)) return
  loading.value = true
  try {
    const [elList, d, vList, imp, clsList, csList, saList] = await Promise.all([
      standardsApi.listDataElements(),
      standardsApi.getDataElementDraft(elementId.value),
      standardsApi.listDataElementVersions(elementId.value),
      standardsApi.analyzeDataElementImpact(elementId.value),
      standardsApi.listClassifications(),
      standardsApi.listCodeSets(),
      modelingApi.listSubjectAreas(),
    ])
    summary.value = elList.find((x) => x.id === elementId.value) ?? null
    draft.value = d
    versions.value = vList
    impacted.value = imp
    classifications.value = clsList
    codeSets.value = csList
    subjectAreas.value = saList

    const tabQ = String(route.query.tab ?? '')
    if (['overview', 'versions', 'impact'].includes(tabQ)) {
      activeTab.value = tabQ as typeof activeTab.value
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function openEdit() {
  if (!draft.value) return
  const d = draft.value
  translateResult.value = null
  Object.assign(form, {
    code: d.code,
    subjectAreaId: d.subjectAreaId,
    cnName: d.cnName,
    enName: d.enName,
    logicalType: d.logicalType,
    lengthVal: d.lengthVal,
    scaleVal: d.scaleVal,
    nullableDefault: d.nullableDefault,
    defaultValue: d.defaultValue ?? '',
    codeSetId: d.codeSetId,
    classificationId: d.classificationId,
    changeSummary: d.changeSummary ?? '',
    lockVersion: d.lockVersion,
  })
  editDrawerVisible.value = true
}

async function autoTranslate() {
  if (!form.cnName.trim()) {
    ElMessage.warning('请先填写中文名')
    return
  }
  try {
    const res = await standardsApi.translatePhrase(form.cnName)
    translateResult.value = res
    const preferred = res.enFullName || res.enName
    if (res.unmatchedSegments.length === 0 && preferred) {
      form.enName = preferred
      ElMessage.success(`已优先填入英文全称 ${preferred}`)
    } else {
      ElMessage.warning(`存在未收录词段（${res.unmatchedSegments.join('、')}），未覆盖英文名`)
    }
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function submitDraft() {
  if (!form.cnName.trim() || !form.enName.trim()) {
    ElMessage.warning('请完整填写中文名与标准英文名')
    return
  }
  saving.value = true
  try {
    const selectedCs = codeSets.value.find((c) => c.id === form.codeSetId)
    await standardsApi.saveDataElementDraft(elementId.value, {
      subjectAreaId: form.subjectAreaId,
      cnName: form.cnName,
      enName: form.enName,
      logicalType: form.logicalType,
      lengthVal: form.lengthVal,
      scaleVal: form.scaleVal,
      nullableDefault: form.nullableDefault,
      defaultValue: form.defaultValue || null,
      codeSetId: form.codeSetId,
      codeSetVersion: selectedCs && selectedCs.latestVersion > 0 ? selectedCs.latestVersion : null,
      classificationId: form.classificationId,
      changeSummary: form.changeSummary,
      lockVersion: form.lockVersion,
    })
    ElMessage.success('数据元草稿已保存')
    editDrawerVisible.value = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}

async function publishNewVersion() {
  const nextVer = (summary.value?.latestVersion ?? 0) + 1
  try {
    await ElMessageBox.confirm(
      `确认发布不可变版本 v${nextVer}？已绑定旧版本的存量模型不会自动变更，可在「下游影响与批量升级」按需升级。`,
      `发布数据元 v${nextVer}`,
      { type: 'warning', confirmButtonText: `确认发布 v${nextVer}`, cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  publishing.value = true
  try {
    const ver = await standardsApi.publishDataElement(elementId.value)
    ElMessage.success(`已发布不可变版本 v${ver.versionNo}`)
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    publishing.value = false
  }
}

async function runBatchUpgrade() {
  if (!safeUpgradeTableIds.value.length) {
    ElMessage.warning('当前没有可自动安全升级的模型表')
    return
  }
  upgrading.value = true
  try {
    const res = await standardsApi.batchUpgradeDataElement(elementId.value, safeUpgradeTableIds.value)
    ElMessage.success(
      `已批量升级 ${res.upgradedTables} 张模型表草稿${res.skippedBreakingTables.length ? `，跳过破坏性变更 ${res.skippedBreakingTables.length} 项` : ''}`
    )
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    upgrading.value = false
  }
}

function handleCrumbClick(idx: number) {
  if (idx === 0) router.push('/standards/data-elements')
}

watch(elementId, () => load())
onMounted(load)
</script>

<template>
  <el-card shadow="never" v-loading="loading">
    <PageHeader
      :title="draft ? `${draft.cnName}（${draft.code}）` : '数据元详情'"
      :crumbs="crumbs"
      :description="draft ? `标准英文名：${draft.enName} · 所属主题域：${subjectAreaLabel(draft.subjectAreaId)}` : ''"
      @crumb-click="handleCrumbClick"
    >
      <el-button :icon="ArrowLeft" @click="router.push('/standards/data-elements')">返回列表</el-button>
      <template v-if="draft && perms.canManageStandards.value">
        <el-button :icon="Edit" @click="openEdit">编辑草稿</el-button>
        <el-button type="primary" :icon="Check" :loading="publishing" @click="publishNewVersion">
          发布 v{{ (summary?.latestVersion ?? 0) + 1 }}
        </el-button>
      </template>
    </PageHeader>

    <template v-if="draft">
      <div class="status-strip">
        <el-tag v-if="summary && summary.latestVersion > 0" type="success" effect="light">
          已发布 v{{ summary.latestVersion }}
        </el-tag>
        <el-tag v-else type="info" effect="light">未发布 · 仅草稿</el-tag>
        <el-tag v-if="summary?.draftModified && (summary?.latestVersion ?? 0) > 0" type="warning" effect="light">
          草稿有未发布改动
        </el-tag>
        <span v-else-if="summary && summary.latestVersion > 0" class="muted-text">当前草稿与最新发布版本一致</span>
        <span class="muted-text">· 下游引用 {{ impacted.length }} 个模型字段</span>
      </div>

      <el-tabs v-model="activeTab">
        <el-tab-pane label="标准定义与发布对比" name="overview">
          <el-descriptions :column="3" border size="small" style="margin-bottom: 18px">
            <el-descriptions-item label="标准编码"><code>{{ draft.code }}</code></el-descriptions-item>
            <el-descriptions-item label="中文名">{{ draft.cnName }}</el-descriptions-item>
            <el-descriptions-item label="标准英文名"><code>{{ draft.enName }}</code></el-descriptions-item>
            <el-descriptions-item label="逻辑类型与精度">
              <code>{{ formatType(draft.logicalType, draft.lengthVal, draft.scaleVal) }}</code>
            </el-descriptions-item>
            <el-descriptions-item label="默认可空">{{ draft.nullableDefault ? '可空' : '非空' }}</el-descriptions-item>
            <el-descriptions-item label="默认值">{{ draft.defaultValue || '-' }}</el-descriptions-item>
            <el-descriptions-item label="所属主题域">{{ subjectAreaLabel(draft.subjectAreaId) }}</el-descriptions-item>
            <el-descriptions-item label="关联码表">
              <el-button
                v-if="draft.codeSetId"
                link
                type="primary"
                @click="router.push(`/standards/code-sets/${draft.codeSetId}`)"
              >
                {{ codeSetName(draft.codeSetId, draft.codeSetVersion) }}
              </el-button>
              <span v-else>无</span>
            </el-descriptions-item>
            <el-descriptions-item label="安全分类分级">{{ className(draft.classificationId) }}</el-descriptions-item>
            <el-descriptions-item label="最近变更说明" :span="3">{{ draft.changeSummary || '-' }}</el-descriptions-item>
          </el-descriptions>

          <div class="section-title">草稿与当前发布版本属性对比</div>
          <el-table :data="diffRows" size="small" border>
            <el-table-column prop="field" label="属性" width="140" />
            <el-table-column label="当前发布版本" min-width="200">
              <template #default="{ row }">
                <span class="muted-val">{{ row.before }}</span>
              </template>
            </el-table-column>
            <el-table-column label="当前草稿内容" min-width="220">
              <template #default="{ row }">
                <span :class="{ 'changed-val': row.changed }">{{ row.after }}</span>
                <el-tag v-if="row.changed && latest" type="warning" size="small" style="margin-left: 8px">已变更</el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane :label="`版本历史 (${versions.length})`" name="versions">
          <el-empty v-if="!versions.length" description="尚未发布任何不可变版本" />
          <el-timeline v-else style="padding-top: 8px">
            <el-timeline-item
              v-for="v in versions"
              :key="v.id"
              :timestamp="`v${v.versionNo} · ${v.publishedBy} · ${formatTime(v.publishedAt)}`"
              placement="top"
            >
              <div class="version-card">
                <div class="version-title">{{ v.cnName }} <code>{{ v.enName }}</code></div>
                <div class="version-meta">
                  类型：<code>{{ formatType(v.logicalType, v.lengthVal, v.scaleVal) }}</code>
                  · 可空：{{ v.nullableDefault ? '是' : '否' }}
                  · 主题域：{{ subjectAreaLabel(v.subjectAreaId) }}
                  · 码表：{{ codeSetName(v.codeSetId, v.codeSetVersion) }}
                  · 分类分级：{{ className(v.classificationId) }}
                </div>
                <div v-if="v.changeSummary" class="version-note">变更说明：{{ v.changeSummary }}</div>
              </div>
            </el-timeline-item>
          </el-timeline>
        </el-tab-pane>

        <el-tab-pane :label="`下游影响与批量升级 (${impacted.length})`" name="impact">
          <div class="impact-toolbar">
            <span class="muted-text">
              共被 {{ impacted.length }} 个模型字段绑定，其中可自动安全升级 {{ safeUpgradeTableIds.length }} 张表
            </span>
            <el-button
              v-if="perms.canManageModels.value || perms.canManageStandards.value"
              type="primary"
              :loading="upgrading"
              :disabled="!safeUpgradeTableIds.length"
              @click="runBatchUpgrade"
            >
              批量升级安全项
            </el-button>
          </div>
          <el-empty v-if="!impacted.length" description="当前暂无模型表绑定此数据元" />
          <el-table v-else :data="impacted" border>
            <el-table-column label="下游模型字段" min-width="220">
              <template #default="{ row }">
                <el-button link type="primary" @click="router.push(`/modeling/tables/${row.modelTableId}`)">
                  <code>{{ row.tableName }}.{{ row.colName }}</code>
                </el-button>
              </template>
            </el-table-column>
            <el-table-column label="绑定版本" width="120">
              <template #default="{ row }">v{{ row.pinnedVersion }} → v{{ row.latestVersion }}</template>
            </el-table-column>
            <el-table-column label="有效分级" width="94">
              <template #default="{ row }">
                <el-tag :type="row.effectiveSecurityLevel >= 3 ? 'danger' : 'info'" effect="light">
                  L{{ row.effectiveSecurityLevel }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="升级风险" width="160">
              <template #default="{ row }">
                <el-tag :type="upgradeTierLabel(row.upgradeTier).type" effect="light">
                  {{ upgradeTierLabel(row.upgradeTier).text }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="diffSummary" label="差异说明" min-width="220" />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </template>

    <el-dialog
      v-model="editDrawerVisible"
      title="编辑数据元草稿"
      width="680px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form :model="form" label-width="96px">
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="标准编码">
              <el-input v-model="form.code" disabled />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="所属主题域">
              <SubjectAreaTreeSelect
                v-model="form.subjectAreaId"
                :subject-areas="subjectAreas"
                placeholder="请选择主题域（可选）"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="中文名" required>
              <div style="display: flex; gap: 6px; width: 100%">
                <el-input v-model="form.cnName" @input="translateResult = null" />
                <el-button @click="autoTranslate">翻译</el-button>
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="标准英文名" required>
              <el-input v-model="form.enName" />
            </el-form-item>
          </el-col>
          <el-col v-if="translateResult" :span="24">
            <WordRootTranslateHelper
              :result="translateResult"
              :current-en-name="form.enName"
              @select-en-name="(val) => (form.enName = val)"
              @retranslate="autoTranslate"
            />
          </el-col>
          <el-col :span="12">
            <el-form-item label="逻辑类型" required>
              <el-select v-model="form.logicalType" style="width: 100%">
                <el-option v-for="t in logicalTypes" :key="t" :label="t" :value="t" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="长度 / 小数位">
              <div style="display: flex; gap: 8px; width: 100%">
                <el-input-number v-model="form.lengthVal" :min="0" :controls="false" placeholder="长度/精度" style="flex: 1" />
                <el-input-number v-model="form.scaleVal" :min="0" :controls="false" placeholder="小数位" style="flex: 1" />
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="关联码表">
              <el-select v-model="form.codeSetId" clearable placeholder="可选" style="width: 100%">
                <el-option
                  v-for="cs in codeSets"
                  :key="cs.id"
                  :label="`${cs.name} (${cs.code}${cs.latestVersion ? ` v${cs.latestVersion}` : ' 未发布'})`"
                  :value="cs.id"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="安全分类分级">
              <el-select v-model="form.classificationId" clearable placeholder="可选" style="width: 100%">
                <el-option v-for="c in classifications" :key="c.id" :label="`${c.name} (L${c.securityLevel})`" :value="c.id" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="默认可空">
              <el-switch v-model="form.nullableDefault" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="默认值">
              <el-input v-model="form.defaultValue" placeholder="可选" />
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="变更说明">
              <el-input v-model="form.changeSummary" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="editDrawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitDraft">保存草稿</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.status-strip {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.muted-text {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 10px;
}

.muted-val {
  color: var(--el-text-color-secondary);
}

.changed-val {
  font-weight: 600;
  color: #1677ff;
}

.impact-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.version-card {
  padding: 12px 14px;
  border: 1px solid #edf0f5;
  border-radius: 6px;
  background: #f8fafc;
}

.version-title {
  font-weight: 600;
  margin-bottom: 6px;
}

.version-meta {
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.version-note {
  margin-top: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
