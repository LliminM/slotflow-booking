<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import {
  ScanLine,
  ShieldAlert,
  CheckCircle2,
  Store,
  Clock,
  ReceiptText,
  Lock,
} from 'lucide-vue-next'
import { storeState, slotflowActions } from '../services/slotflowStore'
import type { VerificationFlowItem } from '../types/slotflow'

const props = defineProps<{
  prefillCode?: string
}>()

const emit = defineEmits<{
  (e: 'notify', msg: string, tone?: 'ok' | 'err'): void
}>()

const clerkAccounts = [
  { id: 1, storeId: 1, name: '王思琪（万象城店长）', role: 'STORE_MANAGER' },
  { id: 2, storeId: 2, name: '陈明轩（前滩太古里店员）', role: 'STORE_CLERK' },
  { id: 3, storeId: 3, name: '陆嘉怡（静安嘉里店员）', role: 'STORE_CLERK' },
]

const selectedClerkId = ref(1)
const codeInput = ref(props.prefillCode || 'SF8842K9A1')
const remarkInput = ref('顾客已到店，前台扫码确认')
const lastResult = ref<{ ok: boolean; title: string; detail: string; flow?: VerificationFlowItem } | null>(null)

watch(
  () => props.prefillCode,
  (val) => {
    if (val) codeInput.value = val
  },
)

const currentClerk = computed(
  () => clerkAccounts.find((c) => c.id === selectedClerkId.value) || clerkAccounts[0],
)

const currentStore = computed(
  () => storeState.stores.find((s) => s.id === currentClerk.value.storeId) || storeState.stores[0],
)

const storeSlots = computed(() =>
  storeState.slots
    .filter((s) => s.storeId === currentStore.value.id)
    .map((s) => {
      const rsvs = storeState.reservations.filter((r) => r.slotId === s.id)
      const verified = rsvs.filter((r) => r.status === 'VERIFIED').length
      const pending = rsvs.filter((r) => r.status === 'RESERVED').length
      return { ...s, verified, pending }
    }),
)

const storeFlows = computed(() =>
  storeState.verificationFlows.filter((f) => f.storeId === currentStore.value.id),
)

const quickCodes = computed(() =>
  storeState.reservations
    .filter((r) => r.status === 'RESERVED')
    .slice(0, 6),
)

async function handleVerify() {
  try {
    const flow = await slotflowActions.verifyCodeByClerk(
      currentClerk.value.storeId,
      currentClerk.value.name,
      codeInput.value,
      remarkInput.value,
    )
    lastResult.value = {
      ok: true,
      title: `核销成功 · 流水键 ${flow.verifyFlowKey}`,
      detail: `套餐「${flow.goodsName}」已通过四重防错校验，双状态机 CAS 已转为 VERIFIED，并同步写入顾客 Redis BitMap 月度打卡。`,
      flow,
    }
    emit('notify', `核销成功！生成唯一流水 ${flow.verifyFlowKey}`, 'ok')
  } catch (err: any) {
    lastResult.value = {
      ok: false,
      title: '核销被安全拦截',
      detail: err.message,
    }
    emit('notify', err.message, 'err')
  }
}
</script>

<template>
  <div class="space-y-6">
    <!-- 店员门店账号隔离顶栏 -->
    <div class="rounded-3xl bg-white p-5 ring-1 ring-slate-200/80 shadow-xs flex flex-col lg:flex-row lg:items-center justify-between gap-4">
      <div class="flex items-center gap-3.5">
        <div class="w-11 h-11 rounded-2xl bg-slate-900 text-white flex items-center justify-center">
          <Store class="w-5 h-5" />
        </div>
        <div>
          <div class="flex items-center gap-2">
            <h2 class="text-base font-semibold text-slate-900">{{ currentStore.name }} · 店员核销台</h2>
            <span class="inline-flex items-center gap-1 text-[11px] font-medium px-2 py-0.5 rounded-full bg-indigo-50 text-indigo-700 ring-1 ring-indigo-200">
              <Lock class="w-3 h-3" /> sys_user.store_id={{ currentClerk.storeId }} 强隔离
            </span>
          </div>
          <p class="text-xs text-slate-500 mt-0.5">
            仅可查看与核销本门店预约，尝试跨店扫码将被服务端严格拦截
          </p>
        </div>
      </div>

      <div class="flex items-center gap-2">
        <span class="text-xs text-slate-500">切换登录店员：</span>
        <select
          v-model="selectedClerkId"
          class="text-xs font-medium bg-slate-50 border border-slate-200 rounded-xl px-3 py-2 text-slate-800"
        >
          <option v-for="c in clerkAccounts" :key="c.id" :value="c.id">
            {{ c.name }} (storeId={{ c.storeId }})
          </option>
        </select>
      </div>
    </div>

    <div class="grid grid-cols-1 lg:grid-cols-12 gap-6">
      <!-- 左侧：超大核销输入框与四重防错实时反馈 -->
      <div class="lg:col-span-5 space-y-5">
        <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs space-y-4">
          <div class="flex items-center justify-between">
            <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2">
              <ScanLine class="w-4 h-4 text-indigo-600" />
              扫码 / 输码一次性核销
            </h3>
            <span class="text-[11px] text-slate-400">权益锁外置 + 双 CAS + 唯一流水键</span>
          </div>

          <div class="space-y-3">
            <input
              v-model="codeInput"
              @keyup.enter="handleVerify"
              type="text"
              placeholder="输入 10 位核销码，如 SF8842K9A1"
              class="w-full rounded-2xl border border-slate-200 bg-slate-50 px-4 py-3.5 text-lg font-mono font-bold tracking-widest uppercase text-slate-900 focus:bg-white focus:border-indigo-500 focus:outline-none"
            />
            <input
              v-model="remarkInput"
              type="text"
              placeholder="核销备注（选填）"
              class="w-full rounded-xl border border-slate-200 px-3.5 py-2 text-xs text-slate-700"
            />
            <button
              @click="handleVerify"
              class="w-full py-3 rounded-2xl bg-slate-900 text-white text-sm font-semibold hover:bg-indigo-600 transition cursor-pointer shadow-sm"
            >
              立即执行四重校验并核销
            </button>
          </div>

          <!-- 快捷待核销码（方便现场演示正常核销 & 跨店拦截） -->
          <div v-if="quickCodes.length > 0" class="pt-2 border-t border-slate-100">
            <div class="text-[11px] text-slate-400 mb-2">
              点击下方任意当前有效预约码快速填入（含其他门店码可用于测试跨店拦截）：
            </div>
            <div class="flex flex-wrap gap-1.5">
              <button
                v-for="r in quickCodes"
                :key="r.id"
                @click="codeInput = r.verifyCode"
                class="px-2.5 py-1 rounded-lg text-[11px] font-mono border transition cursor-pointer"
                :class="
                  r.storeId === currentClerk.storeId
                    ? 'bg-emerald-50 border-emerald-200 text-emerald-800 hover:bg-emerald-100'
                    : 'bg-rose-50 border-rose-200 text-rose-700 hover:bg-rose-100'
                "
              >
                {{ r.verifyCode }} ({{ r.storeName.slice(0, 3) }})
              </button>
            </div>
          </div>

          <!-- 实时核销结果卡片 -->
          <div
            v-if="lastResult"
            class="rounded-2xl p-4 border text-xs space-y-1.5"
            :class="
              lastResult.ok
                ? 'bg-emerald-50/80 border-emerald-200 text-emerald-900'
                : 'bg-rose-50/80 border-rose-200 text-rose-900'
            "
          >
            <div class="font-semibold flex items-center gap-1.5 text-sm">
              <CheckCircle2 v-if="lastResult.ok" class="w-4 h-4 text-emerald-600" />
              <ShieldAlert v-else class="w-4 h-4 text-rose-600" />
              {{ lastResult.title }}
            </div>
            <p class="leading-relaxed opacity-90">{{ lastResult.detail }}</p>
          </div>
        </div>
      </div>

      <!-- 右侧：本店今日排桌进度看板 + 不可变核销流水 -->
      <div class="lg:col-span-7 space-y-5">
        <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs">
          <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2 mb-4">
            <Clock class="w-4 h-4 text-indigo-600" />
            本店分时段排桌与到店进度看板
          </h3>
          <div class="space-y-3">
            <div
              v-for="sl in storeSlots"
              :key="sl.id"
              class="rounded-2xl bg-slate-50 p-3.5 border border-slate-100"
            >
              <div class="flex items-center justify-between text-xs mb-2">
                <div class="font-semibold text-slate-800">
                  {{ sl.slotName }}
                  <span class="font-normal text-slate-500 ml-1">{{ sl.slotDate }} {{ sl.startTime }}-{{ sl.endTime }}</span>
                </div>
                <div class="font-mono text-slate-600">
                  已约 <strong class="text-slate-900">{{ sl.bookedCount }}</strong> / {{ sl.totalCapacity }}
                  · 已核销 <strong class="text-emerald-600">{{ sl.verified }}</strong>
                </div>
              </div>
              <div class="h-2 rounded-full bg-slate-200 overflow-hidden">
                <div
                  class="h-full rounded-full transition-all"
                  :class="
                    sl.bookedCount >= sl.totalCapacity
                      ? 'bg-rose-500'
                      : sl.bookedCount / sl.totalCapacity >= 0.8
                        ? 'bg-amber-500'
                        : 'bg-indigo-600'
                  "
                  :style="{ width: Math.min(100, Math.round((sl.bookedCount / sl.totalCapacity) * 100)) + '%' }"
                />
              </div>
            </div>
          </div>
        </div>

        <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs">
          <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2 mb-4">
            <ReceiptText class="w-4 h-4 text-emerald-600" />
            本店不可变核销流水（Unique Key: VERIFY:{reservationId}）
          </h3>
          <div class="overflow-x-auto">
            <table class="w-full text-left text-xs">
              <thead>
                <tr class="border-b border-slate-100 text-slate-400">
                  <th class="pb-2 font-medium">幂等流水键</th>
                  <th class="pb-2 font-medium">核销码</th>
                  <th class="pb-2 font-medium">套餐名称</th>
                  <th class="pb-2 font-medium">操作店员</th>
                  <th class="pb-2 font-medium">核销时间</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-slate-100">
                <tr v-for="flow in storeFlows" :key="flow.id" class="hover:bg-slate-50/70">
                  <td class="py-2.5 font-mono text-indigo-700 font-medium">{{ flow.verifyFlowKey }}</td>
                  <td class="py-2.5 font-mono">{{ flow.verifyCode }}</td>
                  <td class="py-2.5 text-slate-800">{{ flow.goodsName }}</td>
                  <td class="py-2.5 text-slate-500">{{ flow.clerkName }}</td>
                  <td class="py-2.5 text-slate-400">{{ flow.verifyTime }}</td>
                </tr>
                <tr v-if="storeFlows.length === 0">
                  <td colspan="5" class="py-6 text-center text-slate-400">本门店暂无核销流水</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
