<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Delete, Plus } from '@element-plus/icons-vue'

import type {
  AnalyticsFilter,
  FilterFieldOption,
  FilterOperator,
} from '@/types/analytics'
import {
  FILTER_OPERATOR_OPTIONS,
  filterOperatorNeedsValue,
  filterOperatorUsesList,
  parseInValue,
  shortId,
} from '@/utils/analytics'

defineOptions({ name: 'FilterEditor' })

const props = withDefaults(
  defineProps<{
    modelValue: AnalyticsFilter[]
    fields: FilterFieldOption[]
    disabled?: boolean
  }>(),
  { disabled: false },
)

const emit = defineEmits<{
  (event: 'update:modelValue', value: AnalyticsFilter[]): void
}>()

function cloneFilter(filter: AnalyticsFilter): AnalyticsFilter {
  const operator = filter.operator ?? 'EQ'
  const base: AnalyticsFilter = { fieldId: filter.fieldId ?? '', operator }
  if (!filterOperatorNeedsValue(operator)) {
    return base
  }
  if (operator === 'IN') {
    base.value = Array.isArray(filter.value)
      ? filter.value.map((item) => String(item))
      : typeof filter.value === 'string' && filter.value.trim()
        ? parseInValue(filter.value)
        : []
    return base
  }
  const raw = Array.isArray(filter.value) ? filter.value[0] : filter.value
  base.value = raw === null || raw === undefined ? '' : String(raw)
  return base
}

function cloneFilters(filters: AnalyticsFilter[]): AnalyticsFilter[] {
  return (Array.isArray(filters) ? filters : [])
    .filter((filter) => !!filter && typeof filter === 'object')
    .map((filter) => cloneFilter(filter))
}

const local = ref<AnalyticsFilter[]>(cloneFilters(props.modelValue))
let lastEmitted = JSON.stringify(local.value)
/** IN 编辑态原始文本（保留用户输入中的尾随逗号/空格），避免解析后立即回写导致无法输入多值。 */
let inTexts = new WeakMap<AnalyticsFilter, string>()

watch(
  () => props.modelValue,
  (value) => {
    const incoming = JSON.stringify(cloneFilters(value))
    if (incoming === lastEmitted) {
      return
    }
    lastEmitted = incoming
    local.value = cloneFilters(value)
    inTexts = new WeakMap<AnalyticsFilter, string>()
  },
  { deep: true },
)

watch(
  local,
  (value) => {
    const outgoing = JSON.stringify(value)
    if (outgoing === lastEmitted) {
      return
    }
    lastEmitted = outgoing
    emit('update:modelValue', cloneFilters(value))
  },
  { deep: true },
)

const fieldOptions = computed<FilterFieldOption[]>(() => {
  const options: FilterFieldOption[] = []
  const known = new Set<string>()
  for (const field of props.fields) {
    if (!known.has(field.value)) {
      known.add(field.value)
      options.push(field)
    }
  }
  for (const filter of local.value) {
    const fieldId = filter.fieldId
    if (fieldId && !known.has(fieldId)) {
      known.add(fieldId)
      options.push({
        value: fieldId,
        label: `不可见字段（${shortId(fieldId)}）`,
        dataType: null,
      })
    }
  }
  return options
})

function addFilter(): void {
  if (local.value.length >= 50) {
    return
  }
  local.value.push({
    fieldId: props.fields[0]?.value ?? '',
    operator: 'EQ',
    value: '',
  })
}

function removeFilter(index: number): void {
  local.value.splice(index, 1)
}

function handleOperatorEvent(filter: AnalyticsFilter, rawOperator: unknown): void {
  const operator = String(rawOperator) as FilterOperator
  if (!filterOperatorNeedsValue(operator)) {
    delete filter.value
    return
  }
  if (operator === 'IN') {
    const raw = filter.value
    let text = ''
    if (Array.isArray(raw)) {
      text = raw.map((item) => String(item)).join(', ')
    } else if (raw !== null && raw !== undefined && String(raw).trim() !== '') {
      text = String(raw)
    }
    inTexts.set(filter, text)
    filter.value = parseInValue(text)
    return
  }
  inTexts.delete(filter)
  const raw = filter.value
  if (Array.isArray(raw)) {
    filter.value = raw.join(', ')
  } else if (raw === null || raw === undefined) {
    filter.value = ''
  } else {
    filter.value = String(raw)
  }
}

function valueText(filter: AnalyticsFilter): string {
  if (!filterOperatorNeedsValue(filter.operator)) {
    return ''
  }
  if (filterOperatorUsesList(filter.operator)) {
    if (inTexts.has(filter)) {
      return inTexts.get(filter) ?? ''
    }
    if (Array.isArray(filter.value)) {
      return filter.value.join(', ')
    }
    return filter.value === null || filter.value === undefined ? '' : String(filter.value)
  }
  const raw = Array.isArray(filter.value) ? filter.value[0] : filter.value
  return raw === null || raw === undefined ? '' : String(raw)
}

function setValueText(filter: AnalyticsFilter, rawText: string | number): void {
  const text = rawText === null || rawText === undefined ? '' : String(rawText)
  if (filterOperatorUsesList(filter.operator)) {
    inTexts.set(filter, text)
    filter.value = parseInValue(text)
  } else {
    filter.value = text
  }
}

function valuePlaceholder(operator: FilterOperator): string {
  if (operator === 'IN') {
    return '多个值用逗号分隔，如：华东,华南'
  }
  if (operator === 'LIKE') {
    return '如：%关键字%'
  }
  return '筛选值'
}
</script>

<template>
  <div class="filter-editor">
    <div v-if="local.length === 0" class="muted-text filter-empty">暂无筛选条件</div>
    <div v-for="(filter, index) in local" :key="index" class="filter-row">
      <el-select
        v-model="filter.fieldId"
        class="filter-field"
        filterable
        placeholder="筛选字段"
        :disabled="disabled"
      >
        <el-option
          v-for="option in fieldOptions"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
      <el-select
        v-model="filter.operator"
        class="filter-operator"
        placeholder="操作符"
        :disabled="disabled"
        @change="handleOperatorEvent(filter, $event)"
      >
        <el-option
          v-for="option in FILTER_OPERATOR_OPTIONS"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
      <el-input
        v-if="filterOperatorNeedsValue(filter.operator)"
        :model-value="valueText(filter)"
        class="filter-value"
        :placeholder="valuePlaceholder(filter.operator)"
        :disabled="disabled"
        @update:model-value="setValueText(filter, $event)"
      />
      <span v-else class="muted-text filter-null-hint">无需值</span>
      <el-button
        v-if="!disabled"
        link
        type="danger"
        :icon="Delete"
        class="filter-remove"
        @click="removeFilter(index)"
      >
        移除
      </el-button>
    </div>
    <div v-if="!disabled" class="filter-actions">
      <el-button
        size="small"
        :icon="Plus"
        :disabled="local.length >= 50"
        @click="addFilter"
      >
        添加筛选条件
      </el-button>
      <span class="muted-text">
        最多 50 个筛选条件；操作符由后端白名单校验；IN 多个值用逗号分隔；值由后端预编译参数绑定。
      </span>
    </div>
  </div>
</template>

<style scoped>
.filter-editor {
  width: 100%;
}

.filter-empty {
  margin-bottom: 6px;
}

.filter-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.filter-field {
  width: 220px;
}

.filter-operator {
  width: 170px;
}

.filter-value {
  flex: 1;
  min-width: 180px;
}

.filter-null-hint {
  width: 100px;
}

.filter-remove {
  flex-shrink: 0;
}

.filter-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
</style>
