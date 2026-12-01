<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  code: string
  size?: number
}>()

const cells = computed(() => {
  const n = 21
  const grid: boolean[][] = Array.from({ length: n }, () => Array(n).fill(false))

  const drawFinder = (r0: number, c0: number) => {
    for (let r = 0; r < 7; r++) {
      for (let c = 0; c < 7; c++) {
        const isBorder = r === 0 || r === 6 || c === 0 || c === 6
        const isCenter = r >= 2 && r <= 4 && c >= 2 && c <= 4
        grid[r0 + r][c0 + c] = isBorder || isCenter
      }
    }
  }
  drawFinder(0, 0)
  drawFinder(0, n - 7)
  drawFinder(n - 7, 0)

  let seed = 2166136261
  for (let i = 0; i < props.code.length; i++) {
    seed ^= props.code.charCodeAt(i)
    seed = Math.imul(seed, 16777619)
  }

  const isFinderZone = (r: number, c: number) =>
    (r < 8 && c < 8) || (r < 8 && c >= n - 8) || (r >= n - 8 && c < 8)

  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      if (isFinderZone(r, c)) continue
      seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0
      grid[r][c] = (seed & 3) !== 0 && ((r + c + (seed >>> 8)) % 2 === 0)
    }
  }
  return grid
})
</script>

<template>
  <svg
    :width="size || 136"
    :height="size || 136"
    viewBox="0 0 21 21"
    shape-rendering="crispEdges"
    class="rounded-xl bg-white p-2.5 ring-1 ring-slate-200/80 shadow-xs"
  >
    <rect width="21" height="21" fill="#ffffff" />
    <template v-for="(row, r) in cells" :key="r">
      <template v-for="(filled, c) in row" :key="c">
        <rect v-if="filled" :x="c" :y="r" width="1" height="1" fill="#0F172A" />
      </template>
    </template>
  </svg>
</template>
