import type { PublishPlanView } from '../api/modeling'

export function buildSqlBundle(
  header: { batchNo: string; envCode: string; envName?: string; remark?: string | null },
  planList: PublishPlanView[]
): string {
  const envLabel = header.envName && header.envName !== header.envCode
    ? `${header.envCode} (${header.envName})`
    : header.envCode
  const lines: string[] = [
    `-- ============================================================`,
    `-- 数仓建模平台 · 模型物化 DDL 脚本包`,
    `-- 物化批次: ${header.batchNo} | 目标环境: ${envLabel}`,
    ...(header.remark ? [`-- 变更说明: ${header.remark}`] : []),
    `-- 导出时间: ${new Date().toLocaleString()} | 共包含 ${planList.length} 张表`,
    `-- ============================================================`,
    '',
  ]
  for (const p of planList) {
    lines.push(`-- ------------------------------------------------------------`)
    lines.push(`-- 物化单 #${p.id} | 模型: ${p.tableName} (v${p.modelVersionNo})`)
    lines.push(`-- 目标物理表: ${p.canonicalTargetKey}`)
    lines.push(`-- ------------------------------------------------------------`)
    for (const s of p.statements) {
      const sql = s.ddlSql.trim()
      lines.push(sql.endsWith(';') ? sql : `${sql};`)
    }
    lines.push('')
  }
  return lines.join('\n')
}

export function triggerSqlDownload(content: string, filename: string) {
  const blob = new Blob([content], { type: 'text/sql;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}
