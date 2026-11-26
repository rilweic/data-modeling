<script setup lang="ts">
import { Plus, Search } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, reactive, ref } from 'vue'
import { modelingApi, type ModelTableSummary, type SubjectAreaView } from '../../api/modeling'
import PageHeader from '../../components/PageHeader.vue'
import { usePermissions } from '../../utils/rbac'

const perms = usePermissions()

interface SubjectAreaNode extends SubjectAreaView {
  children?: SubjectAreaNode[]
}

const loading = ref(false)
const keyword = ref('')
const subjectAreas = ref<SubjectAreaView[]>([])
const tables = ref<ModelTableSummary[]>([])

const saDrawer = reactive({
  visible: false,
  saving: false,
  editingId: null as number | null,
  parentId: null as number | null,
  code: '',
  name: '',
  ownerId: 'admin',
})

const tableCountByDomain = computed(() => {
  const counts = new Map<number, number>()
  for (const t of tables.value) {
    if (t.subjectAreaId) {
      counts.set(t.subjectAreaId, (counts.get(t.subjectAreaId) ?? 0) + 1)
    }
  }
  return counts
})

const subjectAreaTree = computed<SubjectAreaNode[]>(() => {
  const kw = keyword.value.trim().toLowerCase()
  const map = new Map<number, SubjectAreaNode>()
  subjectAreas.value.forEach((s) => map.set(s.id, { ...s, children: [] }))
  const roots: SubjectAreaNode[] = []
  map.forEach((node) => {
    if (node.parentId && map.has(node.parentId)) {
      map.get(node.parentId)!.children!.push(node)
    } else {
      roots.push(node)
    }
  })

  if (!kw) return roots

  const filterTree = (nodes: SubjectAreaNode[]): SubjectAreaNode[] => {
    const out: SubjectAreaNode[] = []
    for (const node of nodes) {
      const matchedChildren = node.children ? filterTree(node.children) : []
      const selfMatch =
        node.name.toLowerCase().includes(kw) ||
        node.code.toLowerCase().includes(kw) ||
        (node.ownerId ?? '').toLowerCase().includes(kw)
      if (selfMatch || matchedChildren.length > 0) {
        out.push({ ...node, children: matchedChildren })
      }
    }
    return out
  }
  return filterTree(roots)
})

const parentTreeOptions = computed(() => {
  const excluded = new Set<number>()
  if (saDrawer.editingId != null) {
    const queue = [saDrawer.editingId]
    while (queue.length) {
      const cur = queue.shift()!
      if (excluded.has(cur)) continue
      excluded.add(cur)
      subjectAreas.value.filter((x) => x.parentId === cur).forEach((x) => queue.push(x.id))
    }
  }
  const map = new Map<number, { id: number; label: string; children: any[] }>()
  subjectAreas.value.forEach((s) => {
    if (!excluded.has(s.id)) {
      map.set(s.id, { id: s.id, label: `${s.name} (${s.code})`, children: [] })
    }
  })
  const roots: Array<{ id: number; label: string; children: any[] }> = []
  subjectAreas.value.forEach((s) => {
    const node = map.get(s.id)
    if (!node) return
    if (s.parentId && map.has(s.parentId)) {
      map.get(s.parentId)!.children.push(node)
    } else {
      roots.push(node)
    }
  })
  return roots
})

async function load() {
  loading.value = true
  try {
    const [saList, tList] = await Promise.all([modelingApi.listSubjectAreas(), modelingApi.listTables()])
    subjectAreas.value = saList
    tables.value = tList
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    loading.value = false
  }
}

function openCreateSa(parentId: number | null = null) {
  Object.assign(saDrawer, { visible: true, editingId: null, parentId, code: '', name: '', ownerId: 'admin' })
}

function openEditSa(row: SubjectAreaView) {
  Object.assign(saDrawer, {
    visible: true,
    editingId: row.id,
    parentId: row.parentId,
    code: row.code,
    name: row.name,
    ownerId: row.ownerId ?? 'admin',
  })
}

async function saveSa() {
  if (!saDrawer.name.trim() || (!saDrawer.editingId && !saDrawer.code.trim())) {
    ElMessage.warning('请填写主题域编码与名称')
    return
  }
  saDrawer.saving = true
  try {
    if (saDrawer.editingId) {
      await modelingApi.updateSubjectArea(saDrawer.editingId, {
        parentId: saDrawer.parentId,
        name: saDrawer.name,
        ownerId: saDrawer.ownerId,
      })
    } else {
      await modelingApi.createSubjectArea({
        parentId: saDrawer.parentId,
        code: saDrawer.code,
        name: saDrawer.name,
        ownerId: saDrawer.ownerId,
      })
    }
    ElMessage.success('主题域已保存')
    saDrawer.visible = false
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saDrawer.saving = false
  }
}

async function removeSa(row: SubjectAreaView) {
  try {
    await ElMessageBox.confirm(`确认删除主题域「${row.name}」？`, '删除主题域', { type: 'warning' })
  } catch {
    return
  }
  try {
    await modelingApi.deleteSubjectArea(row.id)
    ElMessage.success('主题域已删除')
    load()
  } catch (e: any) {
    ElMessage.error(e.message)
  }
}

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <PageHeader title="主题域管理" description="维护多级业务主题域树及负责人，供数据元归属与模型设计按业务域组织">
      <el-button v-if="perms.canManageWorkspaceConfig.value" type="primary" :icon="Plus" @click="openCreateSa(null)">
        新建顶级主题域
      </el-button>
    </PageHeader>

    <div class="toolbar">
      <div class="toolbar-filters">
        <el-input
          v-model="keyword"
          placeholder="搜索主题域名称 / 编码 / 负责人"
          :prefix-icon="Search"
          clearable
          style="width: 280px"
        />
      </div>
      <span class="total-hint">共 {{ subjectAreas.length }} 个主题域</span>
    </div>

    <el-table v-loading="loading" :data="subjectAreaTree" row-key="id" default-expand-all>
      <el-table-column prop="name" label="主题域名称" min-width="220" />
      <el-table-column prop="code" label="主题域编码" width="160">
        <template #default="{ row }"><code>{{ row.code }}</code></template>
      </el-table-column>
      <el-table-column prop="ownerId" label="负责人" width="140">
        <template #default="{ row }">{{ row.ownerId || '-' }}</template>
      </el-table-column>
      <el-table-column label="关联模型表" width="120">
        <template #default="{ row }">
          <el-tag :type="(tableCountByDomain.get(row.id) ?? 0) > 0 ? 'primary' : 'info'" effect="light">
            {{ tableCountByDomain.get(row.id) ?? 0 }} 张
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="perms.canManageWorkspaceConfig.value" label="操作" width="220" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openCreateSa(row.id)">新建子域</el-button>
          <el-button link type="primary" @click="openEditSa(row)">编辑</el-button>
          <el-button link type="danger" @click="removeSa(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="saDrawer.visible"
      :title="saDrawer.editingId ? '编辑主题域' : '新建主题域'"
      width="480px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form label-width="96px">
        <el-form-item label="父级主题域">
          <el-tree-select
            v-model="saDrawer.parentId"
            :data="parentTreeOptions"
            :props="{ value: 'id', label: 'label', children: 'children' }"
            check-strictly
            filterable
            clearable
            default-expand-all
            :render-after-expand="false"
            placeholder="无（顶级主题域）"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="主题域编码" required>
          <el-input v-model="saDrawer.code" :disabled="!!saDrawer.editingId" placeholder="如：trd_pay" />
        </el-form-item>
        <el-form-item label="主题域名称" required>
          <el-input v-model="saDrawer.name" placeholder="如：支付子域" />
        </el-form-item>
        <el-form-item label="负责人">
          <el-input v-model="saDrawer.ownerId" placeholder="如：admin" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="saDrawer.visible = false">取消</el-button>
        <el-button type="primary" :loading="saDrawer.saving" @click="saveSa">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.total-hint {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
</style>
