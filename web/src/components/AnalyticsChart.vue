<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { BarChart, LineChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { EChartsOption } from 'echarts'
import type { EChartsType } from 'echarts/core'

// 仅注册 Phase 6 仪表盘需要的折线/柱状图、坐标系、图例/提示与 Canvas 渲染器。
echarts.use([BarChart, LineChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

defineOptions({ name: 'AnalyticsChart' })

const props = withDefaults(
  defineProps<{
    option: EChartsOption | null
    height?: string
  }>(),
  { height: '260px' },
)

const container = ref<HTMLDivElement | null>(null)
let chart: EChartsType | null = null
let resizeObserver: ResizeObserver | null = null

function render(): void {
  if (!chart) {
    return
  }
  if (props.option) {
    chart.setOption(props.option, true)
    chart.resize()
  } else {
    chart.clear()
  }
}

onMounted(() => {
  if (!container.value) {
    return
  }
  chart = echarts.init(container.value)
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => chart?.resize())
    resizeObserver.observe(container.value)
  }
  render()
})

watch(
  () => props.option,
  () => render(),
  { deep: true },
)

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  resizeObserver = null
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div ref="container" class="analytics-chart" :style="{ height }" />
</template>

<style scoped>
.analytics-chart {
  width: 100%;
}
</style>
