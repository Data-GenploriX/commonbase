<script setup lang="ts">
import { computed } from 'vue'

import type { MenuNode } from '@/types/api'
import { resolveMenuIcon } from '@/utils/menu'

defineOptions({ name: 'SidebarMenuItem' })

const props = defineProps<{
  menu: MenuNode
}>()

const children = computed(() => props.menu.children ?? [])
const icon = computed(() => resolveMenuIcon(props.menu))
</script>

<template>
  <el-sub-menu v-if="children.length > 0" :index="menu.path || `menu-group-${menu.id}`">
    <template #title>
      <el-icon><component :is="icon" /></el-icon>
      <span>{{ menu.name }}</span>
    </template>
    <SidebarMenuItem v-for="child in children" :key="child.id" :menu="child" />
  </el-sub-menu>
  <el-menu-item v-else-if="menu.path" :index="menu.path">
    <el-icon><component :is="icon" /></el-icon>
    <template #title>{{ menu.name }}</template>
  </el-menu-item>
</template>
