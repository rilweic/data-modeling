export type DomainSelection = 'ALL' | 'UNASSIGNED' | number

export interface TreeSource {
  id: number
  parentId?: number | null
  code: string
  name: string
}

export type TreeNode<T> = T & { children: TreeNode<T>[] }

export function buildTree<T extends TreeSource>(items: T[]): TreeNode<T>[] {
  const map = new Map<number, TreeNode<T>>()
  items.forEach((item) => map.set(item.id, { ...item, children: [] }))
  const roots: TreeNode<T>[] = []
  map.forEach((node) => {
    if (node.parentId != null && map.has(node.parentId)) {
      map.get(node.parentId)!.children.push(node)
    } else {
      roots.push(node)
    }
  })
  return roots
}

export function filterTree<T extends TreeSource>(
  nodes: TreeNode<T>[],
  keyword: string,
  keepId?: number
): TreeNode<T>[] {
  const kw = keyword.trim().toLowerCase()
  if (!kw) return nodes
  const visit = (list: TreeNode<T>[]): TreeNode<T>[] => {
    const out: TreeNode<T>[] = []
    for (const node of list) {
      const matchedChildren = visit(node.children)
      const selfMatch = node.name.toLowerCase().includes(kw) || node.code.toLowerCase().includes(kw)
      // 保留当前选中节点及其路径，避免搜索时选中项从树里消失（筛选不应改变选中状态）。
      const selected = keepId !== undefined && node.id === keepId
      if (selfMatch || selected || matchedChildren.length > 0) {
        out.push({ ...node, children: selected ? node.children : matchedChildren })
      }
    }
    return out
  }
  return visit(nodes)
}

export function pruneTree<T extends TreeSource>(nodes: TreeNode<T>[], excluded: Set<number>): TreeNode<T>[] {
  return nodes
    .filter((node) => !excluded.has(node.id))
    .map((node) => ({ ...node, children: pruneTree(node.children, excluded) }))
}
