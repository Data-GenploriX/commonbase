import { describe, expect, it } from 'vitest'

import type { AnalyticsFilter } from '@/types/analytics'
import {
  buildApiFilters,
  normalizeQueryDefinition,
  parseInValue,
  validateFilterRows,
} from '@/utils/analytics'

const fields = [
  { id: 'f-bigint', dataType: 'bigint' },
  { id: 'f-numeric', dataType: 'numeric(38, 9)' },
  { id: 'f-int', dataType: 'int4' },
  { id: 'f-number', dataType: 'number' },
  { id: 'f-bool', dataType: 'boolean' },
  { id: 'f-text', dataType: 'varchar(64)' },
  { id: 'f-unknown', dataType: null },
]

function filter(
  fieldId: string,
  operator: AnalyticsFilter['operator'],
  value?: AnalyticsFilter['value'],
): AnalyticsFilter {
  return value === undefined ? { fieldId, operator } : { fieldId, operator, value }
}

describe('M12 筛选值构建：bigint/decimal 精度', () => {
  it('bigint/decimal 保留字符串，不经过 Number() 丢失精度', () => {
    const api = buildApiFilters(
      [
        filter('f-bigint', 'EQ', '9223372036854775807'),
        filter('f-numeric', 'GTE', '12345678901234567890.123456789'),
        filter('f-int', 'EQ', ' 42 '),
      ],
      fields,
    )

    expect(api[0]?.value).toBe('9223372036854775807')
    expect(typeof api[0]?.value).toBe('string')
    expect(api[1]?.value).toBe('12345678901234567890.123456789')
    expect(api[2]?.value).toBe('42')
    // 序列化后的请求体必须仍保留完整十进制文本。
    expect(JSON.stringify(api)).toContain('9223372036854775807')
    expect(JSON.stringify(api)).toContain('12345678901234567890.123456789')
  })

  it('数值类型两侧空白被清理；超出安全整数的未知数值类型保留字符串', () => {
    const api = buildApiFilters(
      [
        filter('f-int', 'GT', '  -9007199254740993  '),
        filter('f-number', 'EQ', '9007199254740993'),
        filter('f-number', 'EQ', '42'),
      ],
      fields,
    )

    expect(api[0]?.value).toBe('-9007199254740993')
    expect(api[1]?.value).toBe('9007199254740993')
    expect(typeof api[1]?.value).toBe('string')
    expect(api[2]?.value).toBe(42)
  })

  it('数值 IN 列表逐项 trim 并保留字符串精度', () => {
    const api = buildApiFilters(
      [filter('f-bigint', 'IN', [' 9223372036854775807 ', '1', '  '])],
      fields,
    )

    expect(api[0]?.value).toEqual(['9223372036854775807', '1'])
    for (const item of api[0]?.value as string[]) {
      expect(typeof item).toBe('string')
    }
  })

  it('布尔字段 true/false 转 boolean，非法值原样交由后端校验', () => {
    const api = buildApiFilters(
      [
        filter('f-bool', 'EQ', ' true '),
        filter('f-bool', 'EQ', 'false'),
        filter('f-bool', 'EQ', ' maybe '),
      ],
      fields,
    )

    expect(api[0]?.value).toBe(true)
    expect(api[1]?.value).toBe(false)
    expect(api[2]?.value).toBe(' maybe ')
  })
})

describe('M12 文本筛选值不丢首尾空格', () => {
  it('文本与未知类型保留用户输入的首尾空格（LIKE/EQ）', () => {
    const api = buildApiFilters(
      [
        filter('f-text', 'LIKE', '  %abc%  '),
        filter('f-text', 'EQ', '  padded  '),
        filter('f-unknown', 'EQ', '  raw  '),
      ],
      fields,
    )

    expect(api[0]?.value).toBe('  %abc%  ')
    expect(api[1]?.value).toBe('  padded  ')
    expect(api[2]?.value).toBe('  raw  ')
  })

  it('文本 IN 数组保留元素原样；逗号分隔文本按分隔符语义去空白', () => {
    const api = buildApiFilters(
      [
        filter('f-text', 'IN', ['  a  ', 'b', '   ']),
        filter('f-text', 'IN', '  a , b  '),
      ],
      fields,
    )

    expect(api[0]?.value).toEqual(['  a  ', 'b'])
    expect(api[1]?.value).toEqual(['a', 'b'])
  })

  it('纯空白单值仍视为缺少值；带有效字符的首尾空格值可通过校验', () => {
    expect(
      validateFilterRows([filter('f-text', 'EQ', '  padded  ')]),
    ).toBeNull()
    expect(validateFilterRows([filter('f-text', 'EQ', '   ')])).toContain('缺少值')
    expect(validateFilterRows([filter('f-text', 'LIKE', '  %x%  ')])).toBeNull()
    expect(validateFilterRows([filter('f-text', 'IN', '   ')])).toContain('至少需要一个值')
  })

  it('空行与无需值的操作符不进入请求体', () => {
    const api = buildApiFilters(
      [
        filter('f-text', 'IS_NULL', 'ignored'),
        filter('f-text', 'IS_NOT_NULL'),
        filter('', 'EQ', 'x'),
        filter('f-text', 'EQ', '   '),
      ],
      fields,
    )

    expect(api).toEqual([
      { fieldId: 'f-text', operator: 'IS_NULL' },
      { fieldId: 'f-text', operator: 'IS_NOT_NULL' },
    ])
  })

  it('parseInValue 仍按中英文逗号/换行拆分为去空白元素', () => {
    expect(parseInValue(' a , b\nc ， d ')).toEqual(['a', 'b', 'c', 'd'])
  })
})

describe('查询方案归一化保留筛选精度', () => {
  it('模板中的 bigint/decimal 字符串值在归一化后保持不变', () => {
    const definition = normalizeQueryDefinition({
      fields: ['f-bigint'],
      filters: [
        { fieldId: 'f-bigint', operator: 'EQ', value: '9223372036854775807' },
        { fieldId: 'f-numeric', operator: 'LT', value: '12345678901234567890.123456789' },
      ],
      sort: [],
    })

    expect(definition.filters[0]?.value).toBe('9223372036854775807')
    expect(definition.filters[1]?.value).toBe('12345678901234567890.123456789')
  })
})
