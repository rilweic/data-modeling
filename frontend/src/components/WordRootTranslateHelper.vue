<script setup lang="ts">
import { Check, Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { computed, reactive, ref } from 'vue'
import {
  standardsApi,
  type TranslationResult,
  type TranslationSegment,
  type WordRootCategory,
} from '../api/standards'
import { usePermissions } from '../utils/rbac'

const props = defineProps<{
  result: TranslationResult | null
  currentEnName?: string
}>()

const emit = defineEmits<{
  (e: 'retranslate'): void
  (e: 'word-root-created'): void
  (e: 'select-en-name', val: string): void
}>()

const perms = usePermissions()
const categories = ref<WordRootCategory[]>([])
const quickAddVisible = ref(false)
const saving = ref(false)
const form = reactive({
  cnName: '',
  enAbbr: '',
  enFull: '',
  category: 'COMMON',
})

const segments = computed<TranslationSegment[]>(() => {
  if (!props.result) return []
  if (props.result.segments?.length) return props.result.segments
  const list: TranslationSegment[] = props.result.matchedRoots.map((r) => ({
    text: r.cnName,
    matched: true,
    enAbbr: r.enAbbr,
    enFull: r.enFull,
    wordRootId: r.id,
  }))
  for (const miss of props.result.unmatchedSegments) {
    list.push({ text: miss, matched: false, enAbbr: null, enFull: null, wordRootId: null })
  }
  return list
})

const hasUnmatched = computed(() => (props.result?.unmatchedSegments.length ?? 0) > 0)
const fullCandidate = computed(() => props.result?.enFullName || props.result?.enName || '')
const abbrCandidate = computed(() => props.result?.enName || '')
const hasDistinctAbbr = computed(() => Boolean(abbrCandidate.value && abbrCandidate.value !== fullCandidate.value))

async function openQuickAdd(cnText: string) {
  if (!categories.value.length) {
    try {
      categories.value = await standardsApi.listWordRootCategories()
    } catch {
      categories.value = []
    }
  }
  const defaultCat = categories.value.some((c) => c.code === 'COMMON')
    ? 'COMMON'
    : (categories.value[0]?.code ?? 'COMMON')
  Object.assign(form, {
    cnName: cnText,
    enAbbr: '',
    enFull: '',
    category: defaultCat,
  })
  quickAddVisible.value = true
}

async function submitQuickAdd() {
  if (!form.cnName.trim() || !form.enAbbr.trim() || !form.enFull.trim()) {
    ElMessage.warning('请完整填写中文词根、英文简称和英文全称')
    return
  }
  saving.value = true
  try {
    await standardsApi.createWordRoot({
      cnName: form.cnName.trim(),
      enAbbr: form.enAbbr.trim(),
      enFull: form.enFull.trim(),
      category: form.category,
      status: 'PUBLISHED',
    })
    ElMessage.success(`已补录并发布词根「${form.cnName.trim()} → ${form.enFull.trim()} (${form.enAbbr.trim().toLowerCase()})」`)
    quickAddVisible.value = false
    emit('word-root-created')
    emit('retranslate')
  } catch (e: any) {
    ElMessage.error(e.message)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div v-if="result && segments.length" class="tr-helper" :class="{ 'is-partial': hasUnmatched, 'is-full': !hasUnmatched }">
    <div class="tr-chips">
      <template v-for="(seg, idx) in segments" :key="`${seg.text}-${idx}`">
        <span v-if="idx > 0" class="tr-plus">+</span>
        <el-tooltip
          v-if="seg.matched"
          :content="`全称：${seg.enFull || seg.enAbbr} · 简称：${seg.enAbbr}`"
          placement="top"
        >
          <span class="tr-chip matched">
            <span>{{ seg.text }}</span>
            <code class="tr-full">{{ seg.enFull || seg.enAbbr }}</code>
            <span v-if="seg.enAbbr && seg.enAbbr !== seg.enFull" class="tr-abbr-hint">({{ seg.enAbbr }})</span>
          </span>
        </el-tooltip>
        <span v-else class="tr-chip unmatched">
          <span>{{ seg.text }}</span>
          <span class="tr-miss-label">未收录</span>
          <el-button
            v-if="perms.canManageStandards.value"
            link
            type="primary"
            size="small"
            :icon="Plus"
            class="tr-add-btn"
            @click="openQuickAdd(seg.text)"
          >
            补录
          </el-button>
        </span>
      </template>
    </div>

    <div v-if="!hasUnmatched" class="tr-candidates">
      <span class="tr-cand-label">选用英文名：</span>
      <button
        type="button"
        class="tr-cand-btn"
        :class="{ active: currentEnName === fullCandidate }"
        @click="emit('select-en-name', fullCandidate)"
      >
        <el-icon v-if="currentEnName === fullCandidate"><Check /></el-icon>
        <span>全称（优先）</span>
        <code>{{ fullCandidate }}</code>
      </button>
      <button
        v-if="hasDistinctAbbr"
        type="button"
        class="tr-cand-btn"
        :class="{ active: currentEnName === abbrCandidate }"
        @click="emit('select-en-name', abbrCandidate)"
      >
        <el-icon v-if="currentEnName === abbrCandidate"><Check /></el-icon>
        <span>简称（备选）</span>
        <code>{{ abbrCandidate }}</code>
      </button>
    </div>

    <div v-else class="tr-note">
      <template v-if="perms.canManageStandards.value">
        存在未收录词段，为避免生成残缺名称，<strong>未自动覆盖英文名</strong>；点击上方「+ 补录」补充缺失词根后将自动重新翻译。
      </template>
      <template v-else>
        存在未收录词段，<strong>未自动覆盖英文名</strong>；请手动填写标准英文名或联系标准管理员补录缺失词根。
      </template>
    </div>

    <el-dialog
      v-model="quickAddVisible"
      title="快速补录词根（保存即发布）"
      width="440px"
      append-to-body
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form :model="form" label-width="84px">
        <el-form-item label="中文词根" required>
          <el-input v-model="form.cnName" placeholder="如：经理" />
        </el-form-item>
        <el-form-item label="英文全称" required>
          <el-input v-model="form.enFull" placeholder="数据元优先使用，如：manager" />
        </el-form-item>
        <el-form-item label="英文简称" required>
          <el-input v-model="form.enAbbr" placeholder="备选缩写，如：mgr（自动转小写）" />
        </el-form-item>
        <el-form-item v-if="categories.length" label="词根分类">
          <el-select v-model="form.category" style="width: 100%">
            <el-option v-for="c in categories" :key="c.code" :label="`${c.name} (${c.code})`" :value="c.code" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="quickAddVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitQuickAdd">保存并重新翻译</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.tr-helper {
  margin: -4px 0 14px 96px;
  padding: 10px 12px;
  border-radius: 6px;
  font-size: 12px;
}

.tr-helper.is-full {
  background: #f6ffed;
  border: 1px solid #b7eb8f;
}

.tr-helper.is-partial {
  background: #fffbe6;
  border: 1px solid #ffe58f;
}

.tr-chips {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 8px;
}

.tr-plus {
  color: var(--el-text-color-secondary);
  font-weight: 500;
}

.tr-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 4px;
  line-height: 20px;
}

.tr-chip.matched {
  background: #ffffff;
  border: 1px solid #95de64;
  color: #237804;
}

.tr-full {
  font-size: 12px;
  font-weight: 600;
  color: #1677ff;
}

.tr-abbr-hint {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.tr-chip.unmatched {
  background: #ffffff;
  border: 1px dashed #faad14;
  color: #ad6800;
}

.tr-miss-label {
  font-size: 11px;
  color: #d48806;
}

.tr-add-btn {
  padding: 0 2px;
  height: auto;
  font-size: 12px;
}

.tr-candidates {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.tr-cand-label {
  color: var(--el-text-color-regular);
}

.tr-cand-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 10px;
  border-radius: 5px;
  border: 1px solid #d9d9d9;
  background: #ffffff;
  color: var(--el-text-color-regular);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s;
}

.tr-cand-btn:hover {
  border-color: #1677ff;
  color: #1677ff;
}

.tr-cand-btn.active {
  border-color: #1677ff;
  background: #e6f4ff;
  color: #0958d9;
  font-weight: 600;
}

.tr-cand-btn code {
  font-size: 12px;
}

.tr-note {
  color: var(--el-text-color-regular);
  line-height: 1.5;
}
</style>
