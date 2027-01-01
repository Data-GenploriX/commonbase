<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Delete, Plus } from '@element-plus/icons-vue'

import FilterEditor from '@/components/FilterEditor.vue'
import type {
  AnalyticsSort,
  DatasetFieldView,
  FilterFieldOption,
  QueryDefinition,
  SortDirection,
} from '@/types/analytics'
import {
  SORT_DIRECTION_OPTIONS,
  fieldOptionLabel,
  normalizeQueryDefinition,
  shortId,
} from '@/utils/analytics'

defineOptions({ name: 'QueryDesigner' })

const props = withDefaults(
  defineProps<{
    modelValue: QueryDefinition
    fields: DatasetFieldView[]
    disabled?: boolean
    showFields?: boolean
    showSort?: boolean
  }>(),
  { disabled: false, showFields: true, showSort: true },
)

const emit = defineEmits<{
  (event: 'update:modelValue', value: QueryDefinition): void
}>()

const local = ref<QueryDefinition>(normalizeQueryDefinition(props.modelValue))
let lastEmitted = JSON.stringify(local.value)

watch(
  local,
  (value) => {
    const normalized = normalizeQueryDefinition(value)
    const outgoing = JSON.stringify(normalized)
    if (outgoing === lastEmitted) {
      return
    }
    lastEmitted = outgoing
    emit('update:modelValue', normalized)
  },
  { deep: true },
)

watch(
  () => props.modelValue,
  (value) => {
    const normalized = normalizeQueryDefinition(value)
    const incoming = JSON.stringify(normalized)
    if (incoming === lastEmitted) {
      return
    }
    lastEmitted = incoming
    if (JSON.stringify(local.value) !== incoming) {
      local.value = normalized
    }
  },
  { deep: true },
)

const fieldOptions = computed<FilterFieldOption[]>(() =>
  props.fields.map((field) => ({
    value: field.id,
    label: fieldOptionLabel(field),
    dataType: field.dataType,
  })),
)

/** 查询字段下拉：包含当前已选但当前不可见的字段（被数据权限隐藏/模板遗留），避免静默丢失。 */
const selectedFieldOptions = computed<FilterFieldOption[]>(() => {
  const options: FilterFieldOption[] = []
  const known = new Set<string>()
  for (const field of fieldOptions.value) {
    known.add(field.value)
    options.push(field)
  }
  for (const fieldId of local.value.fields) {
    if (!known.has(fieldId)) {
      known.add(fieldId)
      options.push({ value: fieldId, label: `不可见字段（${shortId(fieldId)}）` })
    }
  }
  return options
})

const sortFieldOptions = computed<FilterFieldOption[]>(() => {
  const options: FilterFieldOption[] = []
  const known = new Set<string>()
  for (const field of fieldOptions.value) {
    known.add(field.value)
    options.push(field)
  }
  for (const item of local.value.sort) {
    if (item.fieldId && !known.has(item.fieldId)) {
      known.add(item.fieldId)
      options.push({ value: item.fieldId, label: `不可见字段（${shortId(item.fieldId)}）` })
    }
  }
  return options
})

const selectedMaskedCount = computed(
  () =>
    local.value.fields.filter((fieldId) =>
      props.fields.some((field) => field.id === fieldId && field.masked === true),
    ).length,
)

function addSort(): void {
  if (local.value.sort.length >= 10) {
    return
  }
  local.value.sort.push({ fieldId: props.fields[0]?.id ?? '', direction: 'ASC' })
}

function removeSort(index: number): void {
  local.value.sort.splice(index, 1)
}

function setDirection(sort: AnalyticsSort, rawDirection: unknown): void {
  sort.direction = String(rawDirection) === 'DESC' ? 'DESC' : 'ASC'
}

function directionValue(direction: SortDirection): SortDirection {
  return direction === 'DESC' ? 'DESC' : 'ASC'
}
</script>

<template>
  <div class="query-designer">
    <div v-if="showFields" class="designer-section">
      <div class="section-title">查询字段</div>
      <el-select
        v-model="local.fields"
        class="full-width"
        multiple
        filterable
        collapse-tags
        collapse-tags-tooltip
        :disabled="disabled"
        placeholder="选择要返回的字段（必选，至少一个）"
      >
        <el-option
          v-for="option in selectedFieldOptions"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
      <div class="form-hint">
        已选 {{ local.fields.length }} 个字段；字段来自数据集详情（后端已按当前账号 QUERY
        数据权限过滤：DENY 字段不返回，MASK 字段标注“已脱敏”）。
        <template v-if="selectedMaskedCount > 0">
          当前有 {{ selectedMaskedCount }} 个已选字段会被脱敏，查询/导出结果由引擎按策略处理。
        </template>
      </div>
    </div>

    <div class="designer-section">
      <div class="section-title">筛选条件</div>
      <FilterEditor
        v-model="local.filters"
        :fields="fieldOptions"
        :disabled="disabled"
      />
    </div>

    <div v-if="showSort" class="designer-section">
      <div class="section-title">排序</div>
      <div v-if="local.sort.length === 0" class="muted-text sort-empty">暂无排序条件</div>
      <div v-for="(sort, index) in local.sort" :key="index" class="sort-row">
        <el-select
          v-model="sort.fieldId"
          class="sort-field"
          filterable
          placeholder="排序字段"
          :disabled="disabled"
        >
          <el-option
            v-for="option in sortFieldOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
        <el-select
          :model-value="directionValue(sort.direction)"
          class="sort-direction"
          placeholder="方向"
          :disabled="disabled"
          @change="setDirection(sort, $event)"
        >
          <el-option
            v-for="option in SORT_DIRECTION_OPTIONS"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
        <el-button
          v-if="!disabled"
          link
          type="danger"
          :icon="Delete"
          @click="removeSort(index)"
        >
          移除
        </el-button>
      </div>
      <el-button
        v-if="!disabled"
        size="small"
        :icon="Plus"
        :disabled="local.sort.length >= 10"
        @click="addSort"
      >
        添加排序条件
      </el-button>
      <span v-if="!disabled" class="muted-text">最多 10 个排序条件</span>
    </div>
  </div>
</template>

<style scoped>
.query-designer {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.designer-section {
  width: 100%;
}

.section-title {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
}

.sort-empty {
  margin-bottom: 6px;
}

.sort-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.sort-field {
  width: 260px;
}

.sort-direction {
  width: 150px;
}
</style>
