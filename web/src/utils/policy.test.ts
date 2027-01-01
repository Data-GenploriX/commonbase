import { describe, expect, it } from 'vitest'

import type { DataPolicyView } from '@/types/api'
import {
  DATA_POLICY_ACTION_OPTIONS,
  DATA_POLICY_EFFECT_OPTIONS,
  DATA_POLICY_MASK_TYPE_OPTIONS,
  DATA_POLICY_RESOURCE_TYPE_OPTIONS,
  DATA_POLICY_SUBJECT_TYPE_OPTIONS,
  buildDataPolicyPayload,
  createDataPolicyForm,
  dataPolicyEffectText,
  dataPolicyOptionLabel,
  evaluatePolicyRowSupport,
  formatDataPolicyResource,
  formatDataPolicySubject,
  isPolicyRowSupported,
  normalizeDataPolicyView,
  normalizePolicyFilters,
  policyToForm,
  syncPolicyFormConstraints,
  validatePolicyForm,
  type DataPolicyFormModel,
} from '@/utils/policy'

const COLUMN_ID = '33333333-3333-4333-8333-333333333333'
const DATASET_ID = '11111111-1111-4111-8111-111111111111'
const TABLE_ID = '22222222-2222-4222-8222-222222222222'

function row(overrides: Partial<DataPolicyView> = {}): DataPolicyView {
  return {
    id: 7,
    subjectType: 'ROLE',
    subjectId: '2',
    resourceType: 'COLUMN',
    resourceId: COLUMN_ID,
    action: 'QUERY',
    effect: 'MASK',
    maskType: 'PARTIAL',
    enabled: true,
    createdBy: 'admin',
    createdAt: '2026-12-31T10:00:00Z',
    updatedBy: 'admin',
    updatedAt: '2026-12-31T10:00:00Z',
    ...overrides,
  }
}

function form(overrides: Partial<DataPolicyFormModel> = {}): DataPolicyFormModel {
  return {
    subjectType: 'ROLE',
    subjectId: '2',
    resourceType: 'COLUMN',
    resourceId: COLUMN_ID,
    action: 'QUERY',
    effect: 'MASK',
    maskType: 'PARTIAL',
    enabled: true,
    ...overrides,
  }
}

describe('数据策略选项与展示标签', () => {
  it('只提供后端可生效的主体/资源/动作/效果选项（不含 ORG_NODE / PREVIEW）', () => {
    expect(DATA_POLICY_SUBJECT_TYPE_OPTIONS.map((item) => item.value)).toEqual(['USER', 'ROLE'])
    expect(DATA_POLICY_RESOURCE_TYPE_OPTIONS.map((item) => item.value)).toEqual([
      'DATASET',
      'TABLE',
      'COLUMN',
    ])
    expect(DATA_POLICY_ACTION_OPTIONS.map((item) => item.value)).toEqual(['QUERY', 'EXPORT'])
    expect(DATA_POLICY_EFFECT_OPTIONS.map((item) => item.value)).toEqual(['DENY', 'MASK'])
    expect(DATA_POLICY_MASK_TYPE_OPTIONS.map((item) => item.value)).toEqual(['NULL', 'PARTIAL'])
  })

  it('标签映射保留未知值用于展示遗留行', () => {
    expect(dataPolicyOptionLabel(DATA_POLICY_ACTION_OPTIONS, 'QUERY')).toBe('查询（QUERY）')
    expect(dataPolicyOptionLabel(DATA_POLICY_ACTION_OPTIONS, 'PREVIEW')).toBe('PREVIEW')
    expect(dataPolicyOptionLabel(DATA_POLICY_EFFECT_OPTIONS, 'MASK')).toBe('脱敏（MASK）')
    expect(dataPolicyOptionLabel(DATA_POLICY_EFFECT_OPTIONS, null)).toBe('—')
  })

  it('主体/资源展示优先解析标签，否则回退 #ID / 短 ID', () => {
    expect(formatDataPolicySubject('USER', '7', 'alice（alice）')).toBe('用户：alice（alice）')
    expect(formatDataPolicySubject('ROLE', '2')).toBe('角色：#2')
    expect(formatDataPolicySubject('ORG_NODE', 'tree:1')).toBe('ORG_NODE：#tree:1')
    expect(formatDataPolicyResource('DATASET', DATASET_ID, '订单数据集（orders）')).toBe(
      '数据集：订单数据集（orders）',
    )
    expect(formatDataPolicyResource('COLUMN', COLUMN_ID)).toBe('列：33333333…')
    expect(formatDataPolicyResource('ROW', 'row-1')).toBe('ROW：row-1')
  })

  it('效果文案对 MASK 附带脱敏方式，DENY 不附带', () => {
    expect(dataPolicyEffectText({ effect: 'DENY', maskType: null })).toBe('拒绝（DENY）')
    expect(dataPolicyEffectText({ effect: 'MASK', maskType: 'PARTIAL' })).toBe(
      '脱敏（MASK） · 部分脱敏（PARTIAL）',
    )
    expect(dataPolicyEffectText({ effect: 'MASK', maskType: 'NULL' })).toBe(
      '脱敏（MASK） · 置空（NULL）',
    )
    expect(dataPolicyEffectText({ effect: 'ALLOW', maskType: null })).toBe('ALLOW')
  })
})

describe('列表项归一化', () => {
  it('保留主体/资源 ID 字符串，禁止 Number 精度破坏并补默认 enabled', () => {
    const raw = {
      id: 12,
      subjectType: 'USER',
      subjectId: '9007199254740993',
      resourceType: 'DATASET',
      resourceId: DATASET_ID,
      action: 'EXPORT',
      effect: 'DENY',
      maskType: null,
      createdBy: 'admin',
      createdAt: '2026-12-31T10:00:00Z',
    }

    const normalized = normalizeDataPolicyView(raw)

    expect(normalized).not.toBeNull()
    expect(normalized?.subjectId).toBe('9007199254740993')
    expect(typeof normalized?.subjectId).toBe('string')
    expect(normalized?.resourceId).toBe(DATASET_ID)
    expect(normalized?.enabled).toBe(true)
    expect(normalized?.maskType).toBeNull()
    expect(normalized?.updatedBy).toBeNull()
  })

  it('缺失必填字段或非法 id 的项安全丢弃', () => {
    expect(normalizeDataPolicyView(null)).toBeNull()
    expect(normalizeDataPolicyView([])).toBeNull()
    expect(normalizeDataPolicyView({ id: 1, subjectType: 'USER' })).toBeNull()
    expect(normalizeDataPolicyView({ ...row(), id: 0 })).toBeNull()
    expect(normalizeDataPolicyView({ ...row(), subjectId: 7 })).toBeNull()
  })
})

describe('遗留/不支持行判定（只读提示依据）', () => {
  it('当前支持范围内的 USER/ROLE + DATASET/TABLE/COLUMN + QUERY/EXPORT + DENY/MASK 组合均支持', () => {
    expect(isPolicyRowSupported(row())).toBe(true)
    expect(isPolicyRowSupported(row({ resourceType: 'TABLE', effect: 'DENY', maskType: null }))).toBe(true)
    expect(
      isPolicyRowSupported(
        row({ subjectType: 'USER', subjectId: '42', resourceType: 'DATASET', action: 'EXPORT', effect: 'DENY', maskType: null }),
      ),
    ).toBe(true)
    expect(evaluatePolicyRowSupport(row()).reasons).toEqual([])
  })

  it.each([
    ['ORG_NODE 主体', row({ subjectType: 'ORG_NODE', subjectId: 'tree-a:node-1' }), '主体类型'],
    ['非数字主体 ID', row({ subjectType: 'USER', subjectId: 'alice' }), '数字 ID'],
    ['不支持的资源类型', row({ resourceType: 'ROW', effect: 'DENY', maskType: null }), '资源类型'],
    ['非 UUID 资源 ID', row({ resourceId: 'col:orders.phone' }), 'UUID'],
    ['PREVIEW 动作', row({ action: 'PREVIEW' }), '动作'],
    ['不支持的 effect', row({ effect: 'ALLOW', maskType: null }), '效果'],
    ['TABLE + MASK', row({ resourceType: 'TABLE' }), 'MASK 仅允许用于 COLUMN'],
    ['MASK 缺少 maskType', row({ maskType: null }), 'maskType'],
    ['MASK 非法 maskType', row({ maskType: 'HASH' }), 'maskType'],
    ['DENY 携带 maskType', row({ effect: 'DENY', maskType: 'PARTIAL' }), 'DENY 不应携带'],
  ])('%s 判定为遗留/只读并给出原因', (_name, policyRow, reasonKeyword) => {
    const support = evaluatePolicyRowSupport(policyRow)
    expect(support.supported).toBe(false)
    expect(support.reasons.join('；')).toContain(reasonKeyword)
  })
})

describe('表单默认值、转换与联动约束', () => {
  it('新建默认 DENY + DATASET + QUERY + enabled，不产生默认 MASK 组合', () => {
    const initial = createDataPolicyForm()
    expect(initial).toMatchObject({
      subjectType: 'USER',
      resourceType: 'DATASET',
      action: 'QUERY',
      effect: 'DENY',
      maskType: '',
      enabled: true,
    })
    expect(validatePolicyForm({ ...initial, subjectId: '7', resourceId: DATASET_ID })).toBeNull()
  })

  it('受支持行转表单；遗留不支持行返回 null（页面只读不编辑）', () => {
    const converted = policyToForm(row())
    expect(converted).toEqual({
      subjectType: 'ROLE',
      subjectId: '2',
      resourceType: 'COLUMN',
      resourceId: COLUMN_ID,
      action: 'QUERY',
      effect: 'MASK',
      maskType: 'PARTIAL',
      enabled: true,
    })
    expect(policyToForm(row({ action: 'PREVIEW' }))).toBeNull()
    expect(policyToForm(row({ subjectType: 'ORG_NODE', subjectId: 'tree-a:node-1' }))).toBeNull()
    expect(policyToForm(row({ effect: 'DENY', maskType: null }))?.maskType).toBe('')
  })

  it('切换资源/效果时清理非法 mask 组合', () => {
    const columnMask = form()
    expect(syncPolicyFormConstraints(columnMask)).toBe(columnMask)

    const tableMask = syncPolicyFormConstraints(form({ resourceType: 'TABLE' }))
    expect(tableMask.effect).toBe('DENY')
    expect(tableMask.maskType).toBe('')

    const denyWithMask = syncPolicyFormConstraints(form({ effect: 'DENY' }))
    expect(denyWithMask.effect).toBe('DENY')
    expect(denyWithMask.maskType).toBe('')

    const invalidMask = syncPolicyFormConstraints(form({ maskType: 'HASH' as never }))
    expect(invalidMask.effect).toBe('MASK')
    expect(invalidMask.maskType).toBe('')

    const columnWithoutMask = syncPolicyFormConstraints(form({ maskType: '' }))
    expect(columnWithoutMask.effect).toBe('MASK')
    expect(columnWithoutMask.maskType).toBe('')
  })
})

describe('表单校验（与后端 effect/mask 规则 + 可生效 ID 格式）', () => {
  it('接受的合法组合', () => {
    expect(validatePolicyForm(form())).toBeNull()
    expect(
      validatePolicyForm(
        form({
          subjectType: 'USER',
          subjectId: ' 42 ',
          resourceType: 'DATASET',
          resourceId: ` ${DATASET_ID} `,
          effect: 'DENY',
          maskType: '',
        }),
      ),
    ).toBeNull()
    expect(validatePolicyForm(form({ maskType: 'NULL' }))).toBeNull()
  })

  it.each([
    ['缺少主体 ID', form({ subjectId: '  ' }), '主体 ID'],
    ['主体 ID 非数字', form({ subjectId: 'alice' }), '数字 ID'],
    ['主体 ID 超长', form({ subjectId: '1'.repeat(129) }), '128'],
    ['缺少资源 ID', form({ resourceId: '' }), '资源 ID'],
    ['资源 ID 非 UUID', form({ resourceId: 'col:orders.phone' }), 'UUID'],
    ['资源 ID 超长', form({ resourceId: 'a'.repeat(257) }), '256'],
    ['不支持的资源类型', form({ resourceType: 'ROW' as never }), '资源类型'],
    ['不支持的动作', form({ action: 'PREVIEW' as never }), '动作'],
    ['不支持的 effect', form({ effect: 'ALLOW' as never }), '效果'],
    ['MASK 用于 DATASET', form({ resourceType: 'DATASET' }), 'MASK 仅允许用于 COLUMN'],
    ['MASK 用于 TABLE', form({ resourceType: 'TABLE' }), 'MASK 仅允许用于 COLUMN'],
    ['MASK 未选 maskType', form({ maskType: '' }), '脱敏方式'],
    ['DENY 携带 maskType', form({ effect: 'DENY' }), 'DENY 不能携带'],
  ])('%s 被拒绝', (_name, invalidForm, messageKeyword) => {
    const message = validatePolicyForm(invalidForm)
    expect(message).not.toBeNull()
    expect(message).toContain(messageKeyword)
  })
})

describe('请求体构造与筛选归一化', () => {
  it('trim ID、DENY 强制 maskType=null、MASK+COLUMN 保留 maskType', () => {
    const maskPayload = buildDataPolicyPayload(
      form({ subjectId: ' 2 ', resourceId: ` ${COLUMN_ID} `, enabled: false }),
    )
    expect(maskPayload).toEqual({
      subjectType: 'ROLE',
      subjectId: '2',
      resourceType: 'COLUMN',
      resourceId: COLUMN_ID,
      action: 'QUERY',
      effect: 'MASK',
      maskType: 'PARTIAL',
      enabled: false,
    })

    // 即使调用方绕过表单校验传入 DENY+maskType，请求体也不会发送 maskType。
    const denyPayload = buildDataPolicyPayload(
      form({ effect: 'DENY', maskType: 'PARTIAL', resourceType: 'TABLE', resourceId: TABLE_ID }),
    )
    expect(denyPayload.effect).toBe('DENY')
    expect(denyPayload.maskType).toBeNull()

    const maskOnTable = buildDataPolicyPayload(
      form({ resourceType: 'TABLE', resourceId: TABLE_ID, effect: 'MASK' }),
    )
    expect(maskOnTable.maskType).toBeNull()
  })

  it('大数字主体 ID 在请求体中保持字符串，不丢精度', () => {
    const payload = buildDataPolicyPayload(
      form({ subjectType: 'USER', subjectId: '9007199254740993', effect: 'DENY', maskType: '' }),
    )
    expect(payload.subjectId).toBe('9007199254740993')
    expect(typeof payload.subjectId).toBe('string')
    expect(JSON.stringify(payload)).toContain('9007199254740993')
  })

  it('列表筛选 trim 空值与不支持的枚举；保留受支持类型与原始字符串 ID', () => {
    expect(
      normalizePolicyFilters({
        subjectType: 'USER',
        subjectId: ' 9007199254740993 ',
        resourceType: 'TABLE',
        resourceId: ` ${TABLE_ID} `,
      }),
    ).toEqual({
      subjectType: 'USER',
      subjectId: '9007199254740993',
      resourceType: 'TABLE',
      resourceId: TABLE_ID,
    })

    expect(normalizePolicyFilters({ subjectType: '', subjectId: '  ', resourceType: '', resourceId: '' })).toEqual({})
    expect(
      normalizePolicyFilters({ subjectType: 'ORG_NODE', subjectId: 'tree:1', resourceType: 'ROW', resourceId: 'x' }),
    ).toEqual({ subjectId: 'tree:1', resourceId: 'x' })
  })
})
