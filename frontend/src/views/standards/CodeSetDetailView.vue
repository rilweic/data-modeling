<script setup lang="ts">
import { ArrowLeft, CopyDocument, Edit, Promotion } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import PageHeader, { type HeaderCrumb } from '../../components/PageHeader.vue'
import {
  standardsApi,
  type CodeSetCategory,
  type CodeSetDraftView,
  type CodeSetItemInput,
  type CodeSetReferenceView,
  type CodeSetSummary,
  type CodeSetVersionSnapshot,
} from '../../api/standards'
import { usePermissions } from '../../utils/rbac'

const route = useRoute()
const router = useRouter()
const perms = usePermissions()

const codeSetId = computed(() => Number(route.params.id))
const loading = ref(false)
const activeTab = ref<'items' | 'versions' | 'references'>('items')
const sourceMode = ref<'latest' | 'draft'>('latest')

const summary = ref<CodeSetSummary | null>(null)
const draft = ref<CodeSetDraftView | null>(null)
const versions = ref<CodeSetVersionSnapshot[]>([])
const references = ref<CodeSetReferenceView[]>([])
const categories = ref<CodeSetCategory[]>([])

const latestVersion = computed(() => versions.value[0] ?? null)

const categoryPath = computed(() => {
  const catId = summary.value?.categoryId ?? draft.value?.categoryId ?? null
  if (!catId) return '未分类码表'
  const byId = new Map<number, CodeSetCategory>()
  for (const c of categories.value) byId.set(c.id, c)
  const parts: string[] = []
  const visited = new Set<number>()
  let cur: CodeSetCategory | undefined = byId.get(catId)
  while (cur && !visited.has(cur.id)) {
    visited.add(cur.id)
    parts.unshift(cur.name)
    cur = cur.parentId ? byId.get(cur.parentId) : undefined
  }
  return parts.join(' / ') || `#${catId}`
})

const crumbs = computed<HeaderCrumb[]>(() => [
  { label: '码表管理', clickable: true },
  { label: categoryPath.value },
  { label: summary.value?.name || draft.value?.name || `码表 #${codeSetId.value}` },
])

const currentItems = computed<CodeSetItemInput[]>(() => {
  if (sourceMode.value === 'latest' && latestVersion.value) {
    return latestVersion.value.items
  }
  return draft.value?.items ?? []
})

const currentMeta = computed(() => {
  if (sourceMode.value === 'latest' && latestVersion.value) {
    return {
      code: latestVersion.value.code,
      name: latestVersion.value.name,
      changeSummary: latestVersion.value.changeSummary,
      publishedBy: latestVersion.value.publishedBy,
      publishedAt: latestVersion.value.publishedAt,
    }
  }
  return {
    code: draft.value?.code ?? summary.value?.code ?? '',
    name: draft.value?.name ?? summary.value?.name ?? '',
    changeSummary: draft.value?.changeSummary ?? null,
    publishedBy: null as string | null,
    publishedAt: null as string | null,
  }
})

const draftDiffersFromLatest = computed(() => {
  if (!draft.value || !latestVersion.value) return false
  if (draft.value.name !== latestVersion.value.name) return true
  if (draft.value.items.length !== latestVersion.value.items.length) return true
  return draft.value.items.some((it, i) => {
    const v = latestVersion.value!.items[i]
    return !v || it.itemCode !== v.itemCode || it.itemLabel !== v.itemLabel || it.sortOrder !== v.sortOrder
  })
})

function formatTime(ts?: string | null) {
  return ts ? ts.replace('T', ' ').slice(0, 16) : '-'
}

let loadSeq = 0

async function load() {
  const targetId = codeSetId.value
  if (!targetId || Number.isNaN(targetId)) return
  const seq = ++loadSeq
  loading.value = true
  // Clear stale data immediately when switching to a different code set
  if (summary.value?.id !== targetId || draft.value?.codeSetId !== targetId) {
    summary.value = null
    draft.value = null
    versions.value = []
    references.value = []
  }
  try {
    const [allList, d, vList, refList, catList] = await Promise.all([
      standardsApi.listCodeSets(),
      standardsApi.getCodeSetDraft(targetId),
      standardsApi.listCodeSetVersions(targetId),
      standardsApi.listCodeSetReferences(targetId),
      standardsApi.listCodeSetCategories(),
    ])
    // Discard stale out-of-order responses if user already switched to another code set
    if (seq !== loadSeq || targetId !== codeSetId.value) return
    summary.value = allList.find((c) => c.id === targetId) ?? null
    draft.value = d
    versions.value = vList
    references.value = refList
    categories.value = catList
    sourceMode.value = vList.length ? 'latest' : 'draft'

    const tabQ = String(route.query.tab ?? '')
    if (['items', 'versions', 'references'].includes(tabQ)) {
      activeTab.value = tabQ as typeof activeTab.value
    }
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e.message)
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function handlePublish() {
  if (loading.value || !summary.value || summary.value.id !== codeSetId.value) return
  const targetId = summary.value.id
  try {
    await ElMessageBox.confirm(
      `确认将码表「${draft.value?.name || summary.value.name}」发布为不可变版本 v${summary.value.latestVersion + 1}？`,
      '发布码表版本',
      { type: 'info' }
    )
  } catch {
    return
  }
  try {
    const ver = await standardsApi.publishCodeSet(targetId)
    ElMessage.success(`已发布不可变版本 v${ver.versionNo}`)
    await load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

async function copyItemsJson() {
  const text = currentItems.value.map((i) => `${i.itemCode}\t${i.itemLabel}`).join('\n')
  await navigator.clipboard.writeText(text)
  ElMessage.success('枚举码值列表已复制到剪贴板')
}

function goEdit() {
  router.push({ path: '/standards/code-sets', query: { editId: String(codeSetId.value) } })
}

function handleCrumbClick(idx: number) {
  if (idx === 0) router.push('/standards/code-sets')
}

watch(codeSetId, () => load())
onMounted(load)
</script>

<template>
  <el-card shadow="never" v-loading="loading">
    <PageHeader
      :title="currentMeta.name ? `${currentMeta.name}（${currentMeta.code}）` : '码表详情'"
      :crumbs="crumbs"
      :description="`所属目录：${categoryPath} · 共 ${currentItems.length} 个枚举值 · 被 ${references.length} 个数据元引用`"
      @crumb-click="handleCrumbClick"
    >
      <el-button :icon="ArrowLeft" @click="router.push('/standards/code-sets')">返回列表</el-button>
      <template v-if="summary && perms.canManageStandards.value">
        <el-button type="success" :icon="Promotion" @click="handlePublish">发布新版本</el-button>
        <el-button type="primary" :icon="Edit" @click="goEdit">编辑草稿</el-button>
      </template>
    </PageHeader>

    <template v-if="draft || summary">
      <div class="meta-strip">
        <div class="meta-tags">
          <el-tag effect="light">{{ categoryPath }}</el-tag>
          <el-tag v-if="latestVersion" type="success" effect="light">最新定版 v{{ latestVersion.versionNo }}</el-tag>
          <el-tag v-else type="warning" effect="light">仅草稿（未发布）</el-tag>
          <el-tag v-if="draftDiffersFromLatest" type="warning" effect="plain">草稿有未发布修改</el-tag>
          <el-tag v-if="summary?.status === 'DEPRECATED'" type="danger" effect="light">已废弃</el-tag>
        </div>
        <el-radio-group v-if="latestVersion" v-model="sourceMode" size="small">
          <el-radio-button value="latest">查看已定版 v{{ latestVersion.versionNo }}</el-radio-button>
          <el-radio-button value="draft">查看当前草稿</el-radio-button>
        </el-radio-group>
      </div>

      <el-descriptions :column="3" border size="small" style="margin-bottom: 16px">
        <el-descriptions-item label="码表编码"><code>{{ currentMeta.code }}</code></el-descriptions-item>
        <el-descriptions-item label="码表名称">{{ currentMeta.name }}</el-descriptions-item>
        <el-descriptions-item label="所属分类目录">{{ categoryPath }}</el-descriptions-item>
        <el-descriptions-item label="变更说明" :span="2">{{ currentMeta.changeSummary || '-' }}</el-descriptions-item>
        <el-descriptions-item label="最近发布">
          {{ currentMeta.publishedBy ? `${currentMeta.publishedBy} · ${formatTime(currentMeta.publishedAt)}` : '尚未发布' }}
        </el-descriptions-item>
      </el-descriptions>

      <el-tabs v-model="activeTab">
        <el-tab-pane :label="`枚举码值明细 (${currentItems.length})`" name="items">
          <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
            <span style="font-size: 13px; color: var(--el-text-color-secondary)">
              当前展示：<strong>{{ sourceMode === 'latest' && latestVersion ? `已定版 v${latestVersion.versionNo}` : '当前草稿' }}</strong> 的枚举值域定义
            </span>
            <el-button size="small" :icon="CopyDocument" @click="copyItemsJson">复制码值清单</el-button>
          </div>
          <el-table :data="currentItems" border>
            <el-table-column prop="sortOrder" label="排序" width="80" align="center" />
            <el-table-column prop="itemCode" label="枚举值编码" width="220">
              <template #default="{ row }"><code>{{ row.itemCode }}</code></template>
            </el-table-column>
            <el-table-column prop="itemLabel" label="中文业务含义" min-width="260" />
          </el-table>
        </el-tab-pane>

        <el-tab-pane :label="`不可变版本历史 (${versions.length})`" name="versions">
          <el-empty v-if="!versions.length" description="尚未发布任何不可变版本" />
          <el-timeline v-else style="padding-top: 8px">
            <el-timeline-item
              v-for="v in versions"
              :key="v.id"
              :timestamp="`v${v.versionNo} · ${v.publishedBy} · ${formatTime(v.publishedAt)}`"
              placement="top"
            >
              <div class="version-card">
                <div style="font-weight: 600; margin-bottom: 8px">{{ v.name }}</div>
                <div style="display: flex; flex-wrap: wrap; gap: 6px">
                  <el-tag v-for="it in v.items" :key="it.itemCode" effect="light" size="small">
                    {{ it.itemCode }}: {{ it.itemLabel }}
                  </el-tag>
                </div>
                <div v-if="v.changeSummary" style="margin-top: 8px; font-size: 12px; color: var(--el-text-color-secondary)">
                  变更说明：{{ v.changeSummary }}
                </div>
              </div>
            </el-timeline-item>
          </el-timeline>
        </el-tab-pane>

        <el-tab-pane :label="`引用该码表的数据元 (${references.length})`" name="references">
          <el-empty v-if="!references.length" description="当前暂无数据元引用该码表" />
          <el-table v-else :data="references" border>
            <el-table-column prop="code" label="数据元编码" width="180">
              <template #default="{ row }">
                <el-button link type="primary" @click="router.push(`/standards/data-elements/${row.dataElementId}`)">
                  <code>{{ row.code }}</code>
                </el-button>
              </template>
            </el-table-column>
            <el-table-column prop="cnName" label="中文名" min-width="150" />
            <el-table-column prop="enName" label="标准英文名" min-width="150">
              <template #default="{ row }"><code>{{ row.enName }}</code></template>
            </el-table-column>
            <el-table-column label="最新定版引用" width="180">
              <template #default="{ row }">
                <el-tag v-if="row.referencedInPublished" type="success" size="small" effect="light">
                  数据元 v{{ row.latestVersion }} → 码表{{ row.publishedCodeSetVersion ? ` v${row.publishedCodeSetVersion}` : '' }}
                </el-tag>
                <span v-else style="font-size: 12px; color: var(--el-text-color-secondary)">未引用</span>
              </template>
            </el-table-column>
            <el-table-column label="当前草稿引用" width="170">
              <template #default="{ row }">
                <el-tag v-if="row.referencedInDraft" type="warning" size="small" effect="light">
                  草稿 → 码表{{ row.draftCodeSetVersion ? ` v${row.draftCodeSetVersion}` : '（未定版）' }}
                </el-tag>
                <span v-else style="font-size: 12px; color: var(--el-text-color-secondary)">已改绑 / 未引用</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </template>
  </el-card>
</template>

<style scoped>
.meta-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.meta-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.version-card {
  padding: 12px 14px;
  background: #fafafa;
  border: 1px solid #f0f0f0;
  border-radius: 6px;
}
</style>
