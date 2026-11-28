import assert from 'node:assert/strict'
import test from 'node:test'
import { buildTree, filterTree, pruneTree } from '../src/utils/categoryTree.ts'

const nodes = [
  { id: 1, parentId: null, code: 'ROOT_A', name: '根目录A' },
  { id: 2, parentId: 1, code: 'CHILD_A1', name: '子目录A1' },
  { id: 3, parentId: 2, code: 'LEAF_A11', name: '叶子A11' },
  { id: 4, parentId: null, code: 'ROOT_B', name: '根目录B' },
  { id: 5, parentId: 99, code: 'ORPHAN', name: '孤儿节点' },
]

test('buildTree nests children and promotes orphans to roots', () => {
  const tree = buildTree(nodes)
  assert.deepEqual(
    tree.map((n) => n.id),
    [1, 4, 5]
  )
  assert.deepEqual(
    tree[0].children.map((n) => n.id),
    [2]
  )
  assert.deepEqual(
    tree[0].children[0].children.map((n) => n.id),
    [3]
  )
  assert.equal(tree[0].code, 'ROOT_A')
})

test('filterTree keeps matched nodes and their ancestors', () => {
  const tree = buildTree(nodes)
  const byName = filterTree(tree, '叶子')
  assert.deepEqual(
    byName.map((n) => n.id),
    [1]
  )
  assert.deepEqual(
    byName[0].children.map((n) => n.id),
    [2]
  )
  assert.deepEqual(
    byName[0].children[0].children.map((n) => n.id),
    [3]
  )

  const byCode = filterTree(tree, 'root_b')
  assert.deepEqual(
    byCode.map((n) => n.id),
    [4]
  )

  assert.deepEqual(filterTree(tree, '不存在的关键字'), [])
})

test('filterTree keeps the selected node and its subtree while searching', () => {
  const tree = buildTree(nodes)
  const filtered = filterTree(tree, '根目录B', 2)
  assert.deepEqual(
    filtered.map((n) => n.id),
    [1, 4]
  )
  const kept = filtered.find((n) => n.id === 1)
  assert.deepEqual(
    kept.children.map((n) => n.id),
    [2]
  )
  assert.deepEqual(
    kept.children[0].children.map((n) => n.id),
    [3]
  )
})

test('filterTree with empty keyword returns the original nodes', () => {
  const tree = buildTree(nodes)
  assert.equal(filterTree(tree, '   '), tree)
})

test('pruneTree removes the excluded subtree', () => {
  const tree = buildTree(nodes)
  const pruned = pruneTree(tree, new Set([2]))
  assert.deepEqual(
    pruned.map((n) => n.id),
    [1, 4, 5]
  )
  assert.deepEqual(pruned[0].children, [])
})
