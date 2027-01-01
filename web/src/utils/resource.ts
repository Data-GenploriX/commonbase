import type { ResourceView } from '@/types/api'

export type ResourceTagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

/** 资源类型中文名。 */
export function resourceTypeLabel(type: string): string {
  if (type === 'MENU') {
    return '菜单'
  }
  if (type === 'BUTTON') {
    return '按钮'
  }
  if (type === 'API') {
    return '接口'
  }
  return type || '未知'
}

/** 资源类型对应的 el-tag type。 */
export function resourceTypeTag(type: string): ResourceTagType {
  if (type === 'MENU') {
    return 'primary'
  }
  if (type === 'BUTTON') {
    return 'warning'
  }
  if (type === 'API') {
    return 'info'
  }
  return 'danger'
}

/** 深度优先展平资源树。 */
export function flattenResourceTree(nodes: ResourceView[]): ResourceView[] {
  const result: ResourceView[] = []
  const walk = (list: ResourceView[]): void => {
    for (const node of list) {
      result.push(node)
      walk(node.children ?? [])
    }
  }
  walk(nodes)
  return result
}

export interface ResourceOption {
  id: number
  label: string
  depth: number
}

function collectSubtreeIds(node: ResourceView, target: Set<number>): void {
  target.add(node.id)
  for (const child of node.children ?? []) {
    collectSubtreeIds(child, target)
  }
}

/**
 * 生成「父级资源」下拉选项（带层级缩进）。
 * excludeId 存在时排除该节点及其全部子孙，避免把资源挂到自己或自己的后代下面。
 */
export function buildResourceOptions(
  nodes: ResourceView[],
  excludeId?: number | null,
): ResourceOption[] {
  const excluded = new Set<number>()
  if (excludeId !== null && excludeId !== undefined) {
    const target = flattenResourceTree(nodes).find((node) => node.id === excludeId)
    if (target) {
      collectSubtreeIds(target, excluded)
    }
  }

  const options: ResourceOption[] = []
  const walk = (list: ResourceView[], depth: number): void => {
    for (const node of list) {
      if (excluded.has(node.id)) {
        continue
      }
      const indent = depth > 0 ? '　'.repeat(depth) : ''
      options.push({ id: node.id, label: `${indent}${node.name}（${node.code}）`, depth })
      walk(node.children ?? [], depth + 1)
    }
  }
  walk(nodes, 0)
  return options
}
