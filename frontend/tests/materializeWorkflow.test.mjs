import assert from 'node:assert/strict'
import test from 'node:test'
import { useMaterializeWorkflow } from '../src/components/materializeWorkflow.ts'

function deferred() {
  let resolve, reject
  const promise = new Promise((ok, fail) => { resolve = ok; reject = fail })
  return { promise, resolve, reject }
}
const accept = async () => true
const forbidden = () => assert.fail('unexpected submission')
const ready = (flow, env = 1) => flow.preview(env, async () => ({ environmentId: env, items: [] }))

test('switching targets clears the old preview and ignores a late response', async () => {
  const flow = useMaterializeWorkflow()
  await ready(flow)
  const slow = deferred()
  const oldRequest = flow.preview(2, () => slow.promise)
  assert.equal(flow.currentPreview.value, null)
  await flow.submit(2, accept, forbidden)
  await ready(flow, 3)
  slow.resolve({ environmentId: 2 })
  await oldRequest
  assert.equal(flow.currentPreview.value.environmentId, 3)
  await flow.submit(2, accept, forbidden)
})

test('preview failure blocks submission and re-comparison recovers', async () => {
  const flow = useMaterializeWorkflow()
  await ready(flow)
  await flow.preview(2, async () => { throw Error('连接失败') })
  assert.equal(flow.error.value, '连接失败')
  await flow.submit(2, accept, forbidden)
  await flow.preview(2, async () => ({ environmentId: 1 }))
  assert.equal(flow.phase.value, 'error')
  await ready(flow, 2)
  assert.equal(flow.phase.value, 'ready')
})

test('reset invalidates outstanding preview and confirmation', async () => {
  const flow = useMaterializeWorkflow()
  const old = deferred()
  const request = flow.preview(1, () => old.promise)
  flow.reset()
  await ready(flow)
  old.reject(Error('old session'))
  await request
  assert.equal(flow.error.value, '')
  const confirmation = deferred()
  const pending = flow.submit(1, () => confirmation.promise, forbidden)
  flow.reset()
  await ready(flow, 2)
  confirmation.resolve(true)
  await pending
  assert.equal(flow.currentPreview.value.environmentId, 2)
})

test('confirmation and submission are each single-flight; receipt belongs to its session', async () => {
  const flow = useMaterializeWorkflow()
  await ready(flow)
  const confirmation = deferred(), response = deferred(), sent = deferred()
  const submitted = flow.submit(1, () => confirmation.promise, async preview => {
    sent.resolve(preview.environmentId)
    return response.promise
  })
  await flow.submit(1, accept, forbidden)
  confirmation.resolve(true)
  assert.equal(await sent.promise, 1)
  await flow.submit(1, accept, forbidden)
  flow.reset()
  await ready(flow, 2)
  response.resolve({ batch: { id: 7 } })
  assert.equal(await submitted, undefined)
  assert.equal(flow.result.value, null)
  assert.equal(flow.currentPreview.value.environmentId, 2)
})

test('cancel preserves preview; failure is surfaced; success enters receipt once', async () => {
  const flow = useMaterializeWorkflow()
  await ready(flow)
  await flow.submit(1, async () => false, forbidden)
  assert.equal(flow.phase.value, 'ready')
  await assert.rejects(flow.submit(1, accept, async () => { throw Error('提交失败') }), /提交失败/)
  assert.equal(flow.phase.value, 'ready')
  const receipt = { batch: { id: 3 } }
  assert.equal(await flow.submit(1, accept, async () => receipt), receipt)
  assert.equal(flow.result.value, receipt)
  assert.equal(flow.phase.value, 'receipt')
  await flow.submit(1, accept, forbidden)
})
