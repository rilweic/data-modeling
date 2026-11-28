import { computed, shallowRef } from 'vue'
import type { CommitBatchResult, MaterializePreviewResult } from '../api/modeling'

type Preview = MaterializePreviewResult
type State =
  | { phase: 'pick' }
  | { phase: 'loading' }
  | { phase: 'error'; message: string }
  | { phase: 'ready' | 'confirming' | 'submitting'; preview: Preview }
  | { phase: 'receipt'; result: CommitBatchResult }

export function useMaterializeWorkflow() {
  const state = shallowRef<State>({ phase: 'pick' })
  const busy = computed(() => state.value.phase === 'confirming' || state.value.phase === 'submitting')
  function reset() {
    state.value = { phase: 'pick' }
  }

  // Object identity binds each completion to the request and dialog session that started it.
  async function preview(environmentId: number, load: () => Promise<Preview>) {
    if (busy.value) return
    const request = { phase: 'loading' } as const
    state.value = request
    try {
      const result = await load()
      if (state.value !== request) return
      if (result.environmentId !== environmentId) throw new Error('预览环境已变化，请重新比对')
      state.value = { phase: 'ready', preview: result }
    } catch (error) {
      if (state.value === request) {
        state.value = { phase: 'error', message: error instanceof Error ? error.message : '预览失败，请重新比对' }
      }
    }
  }

  async function submit(
    environmentId: number,
    confirm: () => Promise<boolean>,
    send: (preview: Preview) => Promise<CommitBatchResult>,
  ) {
    const ready = state.value
    if (ready.phase !== 'ready' || ready.preview.environmentId !== environmentId) return
    const confirming = { phase: 'confirming', preview: ready.preview } as const
    const submitting = { phase: 'submitting', preview: ready.preview } as const
    state.value = confirming
    try {
      const accepted = await confirm()
      if (state.value !== confirming) return
      if (!accepted) {
        state.value = ready
        return
      }
      state.value = submitting
      const result = await send(submitting.preview)
      if (state.value !== submitting) return
      state.value = { phase: 'receipt', result }
      return result
    } catch (error) {
      if (state.value !== submitting && state.value !== confirming) return
      state.value = ready
      throw error
    }
  }

  return {
    phase: computed(() => state.value.phase),
    result: computed(() => state.value.phase === 'receipt' ? state.value.result : null),
    currentPreview: computed(() => 'preview' in state.value ? state.value.preview : null),
    error: computed(() => state.value.phase === 'error' ? state.value.message : ''),
    busy, reset, preview, submit,
  }
}
