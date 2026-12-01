<script setup lang="ts">
import { ref } from 'vue'
import {
  Smartphone,
  ScanLine,
  LayoutDashboard,
  Activity,
  Server,
  SlidersHorizontal,
  X,
  CheckCircle2,
  AlertCircle,
} from 'lucide-vue-next'
import type { RoleTab } from './types/slotflow'
import { apiConfig, storeState } from './services/slotflowStore'
import CustomerMobileView from './components/CustomerMobileView.vue'
import ClerkTerminalView from './components/ClerkTerminalView.vue'
import AdminHqView from './components/AdminHqView.vue'

const activeRole = ref<RoleTab>('customer')
const clerkPrefillCode = ref<string>('SF8842K9A1')
const showApiModal = ref(false)
const toast = ref<{ text: string; tone: 'ok' | 'err' } | null>(null)
let toastTimer: number | undefined

function showNotify(msg: string, tone: 'ok' | 'err' = 'ok') {
  toast.value = { text: msg, tone }
  if (toastTimer) window.clearTimeout(toastTimer)
  toastTimer = window.setTimeout(() => {
    toast.value = null
  }, 4200)
}

function jumpToClerkWithCode(code: string) {
  clerkPrefillCode.value = code
  activeRole.value = 'clerk'
  showNotify(`已携核销码 ${code} 切换至门店店员核销台`, 'ok')
}
</script>

<template>
  <div class="min-h-screen flex flex-col">
    <!-- 顶部毛玻璃导航栏 -->
    <header class="sticky top-0 z-30 glass-panel border-b border-slate-200/80">
      <div class="max-w-7xl mx-auto px-4 sm:px-6 h-16 flex items-center justify-between gap-3">
        <!-- Logo -->
        <div class="flex items-center gap-3">
          <div class="w-9 h-9 rounded-2xl bg-gradient-to-br from-slate-900 to-indigo-600 text-white flex items-center justify-center font-bold text-sm shadow-xs">
            SF
          </div>
          <div class="leading-tight">
            <div class="font-bold text-slate-900 tracking-tight text-[15px]">
              SlotFlow <span class="font-normal text-slate-400">刻约</span>
            </div>
            <div class="text-[11px] text-slate-500 hidden sm:block">
              连锁 O2O 分时预约与高并发履约三端工作台
            </div>
          </div>
        </div>

        <!-- 三角色切换器 -->
        <nav class="flex items-center bg-slate-100/90 p-1 rounded-2xl border border-slate-200/70">
          <button
            @click="activeRole = 'customer'"
            class="px-3.5 py-1.5 rounded-xl text-xs font-semibold transition flex items-center gap-1.5 cursor-pointer"
            :class="
              activeRole === 'customer'
                ? 'bg-white text-slate-900 shadow-xs'
                : 'text-slate-600 hover:text-slate-900'
            "
          >
            <Smartphone class="w-3.5 h-3.5" /> 顾客 H5 端
          </button>
          <button
            @click="activeRole = 'clerk'"
            class="px-3.5 py-1.5 rounded-xl text-xs font-semibold transition flex items-center gap-1.5 cursor-pointer"
            :class="
              activeRole === 'clerk'
                ? 'bg-white text-slate-900 shadow-xs'
                : 'text-slate-600 hover:text-slate-900'
            "
          >
            <ScanLine class="w-3.5 h-3.5" /> 店员核销台
          </button>
          <button
            @click="activeRole = 'admin'"
            class="px-3.5 py-1.5 rounded-xl text-xs font-semibold transition flex items-center gap-1.5 cursor-pointer"
            :class="
              activeRole === 'admin'
                ? 'bg-white text-slate-900 shadow-xs'
                : 'text-slate-600 hover:text-slate-900'
            "
          >
            <LayoutDashboard class="w-3.5 h-3.5" /> 品牌总部后台
          </button>
        </nav>

        <!-- 数据源模式切换（演示引擎 vs 真实 Spring Boot 后端） -->
        <div class="flex items-center gap-2">
          <button
            @click="apiConfig.mode = apiConfig.mode === 'demo' ? 'live' : 'demo'"
            class="px-3 py-1.5 rounded-xl text-xs font-medium border transition cursor-pointer inline-flex items-center gap-1.5"
            :class="
              apiConfig.mode === 'demo'
                ? 'bg-emerald-50 border-emerald-200 text-emerald-700'
                : 'bg-indigo-50 border-indigo-200 text-indigo-700'
            "
          >
            <Server class="w-3.5 h-3.5" />
            {{ apiConfig.mode === 'demo' ? '三端联动演示模式' : '真实后端 API 模式' }}
          </button>
          <button
            @click="showApiModal = true"
            class="p-2 rounded-xl border border-slate-200 bg-white text-slate-600 hover:text-slate-900 cursor-pointer"
            title="配置真实后端 API 与 Token"
          >
            <SlidersHorizontal class="w-4 h-4" />
          </button>
        </div>
      </div>
    </header>

    <!-- 全局悬浮提示 -->
    <div v-if="toast" class="fixed top-20 right-5 z-50 max-w-md">
      <div
        class="rounded-2xl px-4 py-3 shadow-lg border text-xs font-medium flex items-center gap-2.5 glass-panel"
        :class="
          toast.tone === 'ok'
            ? 'border-emerald-200 text-emerald-900'
            : 'border-rose-200 text-rose-900'
        "
      >
        <CheckCircle2 v-if="toast.tone === 'ok'" class="w-4 h-4 text-emerald-600 shrink-0" />
        <AlertCircle v-else class="w-4 h-4 text-rose-600 shrink-0" />
        <span>{{ toast.text }}</span>
      </div>
    </div>

    <!-- 主内容区 -->
    <main class="flex-1 max-w-7xl w-full mx-auto px-4 sm:px-6 py-6 space-y-6">
      <CustomerMobileView
        v-if="activeRole === 'customer'"
        @notify="showNotify"
        @jump-clerk="jumpToClerkWithCode"
      />
      <ClerkTerminalView
        v-else-if="activeRole === 'clerk'"
        :prefill-code="clerkPrefillCode"
        @notify="showNotify"
      />
      <AdminHqView v-else @notify="showNotify" />

      <!-- 底部实时系统架构事件总线（透视 Redis / MySQL CAS / Outbox / ZSet 联动） -->
      <section class="rounded-3xl bg-slate-900 text-slate-100 p-5 shadow-sm">
        <div class="flex items-center justify-between mb-3">
          <h3 class="text-xs font-semibold tracking-wide uppercase text-slate-300 flex items-center gap-2">
            <Activity class="w-4 h-4 text-emerald-400" />
            SlotFlow 实时底层状态机与消息事件流（三端共享）
          </h3>
          <span class="text-[11px] text-slate-400">
            Redisson RLock · Lua 预扣 · Outbox Relay · ZSet ZPOPMIN · ShedLock 对账
          </span>
        </div>
        <div class="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-2.5 max-h-40 overflow-y-auto">
          <div
            v-for="ev in storeState.eventFeed.slice(0, 6)"
            :key="ev.id"
            class="rounded-2xl bg-white/5 border border-white/10 p-3 text-xs"
          >
            <div class="flex items-center justify-between text-[10px] mb-1">
              <span
                class="font-semibold px-1.5 py-0.5 rounded"
                :class="{
                  'bg-emerald-500/20 text-emerald-300': ev.tone === 'emerald',
                  'bg-indigo-500/20 text-indigo-300': ev.tone === 'indigo',
                  'bg-amber-500/20 text-amber-300': ev.tone === 'amber',
                  'bg-rose-500/20 text-rose-300': ev.tone === 'rose',
                }"
              >
                {{ ev.actor }}
              </span>
              <span class="text-slate-400 font-mono">{{ ev.time }}</span>
            </div>
            <div class="font-medium text-white truncate">{{ ev.title }}</div>
            <div class="text-[11px] text-slate-400 mt-0.5 line-clamp-2">{{ ev.detail }}</div>
          </div>
        </div>
      </section>
    </main>

    <!-- 真实后端 API 连接配置弹窗 -->
    <div
      v-if="showApiModal"
      class="fixed inset-0 z-50 bg-slate-900/40 backdrop-blur-xs flex items-center justify-center p-4"
    >
      <div class="w-full max-w-md rounded-3xl bg-white p-6 shadow-2xl space-y-4">
        <div class="flex items-center justify-between">
          <h3 class="text-base font-semibold text-slate-900">真实 Spring Boot 后端联调配置</h3>
          <button @click="showApiModal = false" class="p-1 text-slate-400 hover:text-slate-700 cursor-pointer">
            <X class="w-5 h-5" />
          </button>
        </div>
        <div class="space-y-3 text-xs">
          <div>
            <label class="block text-slate-500 mb-1">运行模式</label>
            <select v-model="apiConfig.mode" class="w-full rounded-xl border border-slate-200 px-3 py-2">
              <option value="demo">三端联动演示模式（零中间件离线可演练）</option>
              <option value="live">真实后端 API 模式（代理至 81 / 82 端口）</option>
            </select>
          </div>
          <div>
            <label class="block text-slate-500 mb-1">顾客端 Mobile API (默认 /api/mobile -> :82)</label>
            <input v-model="apiConfig.mobileBaseUrl" class="w-full rounded-xl border border-slate-200 px-3 py-2 font-mono" />
          </div>
          <div>
            <label class="block text-slate-500 mb-1">顾客端 Sa-Token (Authorization)</label>
            <input v-model="apiConfig.mobileToken" placeholder="登录后获取的 Sa-Token" class="w-full rounded-xl border border-slate-200 px-3 py-2 font-mono" />
          </div>
          <div>
            <label class="block text-slate-500 mb-1">管理端 Admin API (默认 /api/admin -> :81)</label>
            <input v-model="apiConfig.adminBaseUrl" class="w-full rounded-xl border border-slate-200 px-3 py-2 font-mono" />
          </div>
          <div>
            <label class="block text-slate-500 mb-1">管理端 / 店员端 JWT Token</label>
            <input v-model="apiConfig.adminToken" placeholder="后台登录返回的 JWT Token" class="w-full rounded-xl border border-slate-200 px-3 py-2 font-mono" />
          </div>
        </div>
        <div class="flex justify-end pt-2">
          <button
            @click="showApiModal = false"
            class="px-4 py-2 rounded-xl bg-slate-900 text-white text-xs font-medium cursor-pointer"
          >
            保存配置
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
