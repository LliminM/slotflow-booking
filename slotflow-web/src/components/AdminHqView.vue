<script setup lang="ts">
import {
  BarChart3,
  Flame,
  Plus,
  Minus,
  RefreshCw,
  AlertTriangle,
  Database,
  Send,
  CalendarPlus,
  Bug,
} from 'lucide-vue-next'
import { storeState, dashboardMetrics, slotflowActions } from '../services/slotflowStore'

const emit = defineEmits<{
  (e: 'notify', msg: string, tone?: 'ok' | 'err'): void
}>()

async function handleAdjust(slotId: number, delta: number) {
  try {
    await slotflowActions.adjustSlotCapacity(slotId, delta)
    emit(
      'notify',
      delta > 0
        ? `扩容 +${delta} 席成功，已刷新 Redis 快照并触发候补顺延转正`
        : `缩容 ${delta} 席成功，已同步更新 Redis 余量`,
      'ok',
    )
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleBatchRelease(storeId: number) {
  try {
    const count = await slotflowActions.batchReleaseSlots(storeId)
    emit('notify', `幂等批量放号成功，新增 ${count} 个可约时段并预热 Redis`, 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleRetryMsg(id: number) {
  try {
    await slotflowActions.retryOutboxMessage(id)
    emit('notify', `Outbox 消息 #${id} 人工重投成功！`, 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleReconcile(kind: 'db' | 'redis') {
  try {
    const summary = await slotflowActions.triggerReconcile(kind)
    emit('notify', summary, 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

function handleInjectDrift() {
  slotflowActions.injectRedisDriftForDemo()
  emit('notify', '已模拟 Redis 缓存漂移故障，请点击「Redis 快照校准」验证自动自愈', 'err')
}
</script>

<template>
  <div class="space-y-6">
    <!-- 顶部 4 张 Bento KPI 指标卡 -->
    <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
      <div class="rounded-3xl bg-white p-5 ring-1 ring-slate-200/80 shadow-xs">
        <div class="text-xs text-slate-500">全网今日 / 7日合并 UV (HyperLogLog)</div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-slate-900">{{ dashboardMetrics.totalDailyUv }}</span>
          <span class="text-xs font-medium text-indigo-600">/ {{ dashboardMetrics.totalPeriodUv }}</span>
        </div>
        <div class="mt-1.5 text-[11px] text-slate-400">PFCOUNT 多键低内存去重统计</div>
      </div>

      <div class="rounded-3xl bg-white p-5 ring-1 ring-slate-200/80 shadow-xs">
        <div class="text-xs text-slate-500">全局开放时段满载率</div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-slate-900">{{ dashboardMetrics.occupancyRate }}%</span>
          <span class="text-xs text-slate-500">
            ({{ dashboardMetrics.totalBooked }}/{{ dashboardMetrics.totalCap }})
          </span>
        </div>
        <div class="mt-1.5 text-[11px] text-emerald-600">实时同步 MySQL & Redis 快照</div>
      </div>

      <div class="rounded-3xl bg-white p-5 ring-1 ring-slate-200/80 shadow-xs">
        <div class="text-xs text-slate-500">到店核销率 / 核销流水</div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-emerald-600">{{ dashboardMetrics.verifyRate }}%</span>
          <span class="text-xs text-slate-500">{{ dashboardMetrics.verifiedFlowsCount }} 条唯一流水</span>
        </div>
        <div class="mt-1.5 text-[11px] text-slate-400">三方状态机防资损 100% 守护</div>
      </div>

      <div class="rounded-3xl bg-white p-5 ring-1 ring-slate-200/80 shadow-xs">
        <div class="text-xs text-slate-500">ZSet 候补排队人数 / 满载预警</div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-amber-600">{{ dashboardMetrics.waitingCount }}</span>
          <span class="text-xs text-rose-600">{{ dashboardMetrics.hotAlerts.length }} 个黄金时段预警</span>
        </div>
        <div class="mt-1.5 text-[11px] text-slate-400">支持临时加号自动触发转正</div>
      </div>
    </div>

    <div class="grid grid-cols-1 lg:grid-cols-12 gap-6">
      <!-- 左侧：黄金时段满载预警 + 门店动态调容与批量放号 -->
      <div class="lg:col-span-7 space-y-6">
        <!-- 黄金时段预警 -->
        <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs">
          <div class="flex items-center justify-between mb-4">
            <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2">
              <Flame class="w-4 h-4 text-rose-500" />
              黄金时段满载率预警（满载 >= 80% 或余量 <= 2）
            </h3>
            <span class="text-[11px] text-slate-400">点「+1 加号」可即时触发 ZPOPMIN 候补转正</span>
          </div>

          <div class="space-y-2.5">
            <div
              v-for="alert in dashboardMetrics.hotAlerts"
              :key="alert.slot.id"
              class="rounded-2xl bg-slate-50 p-3.5 border border-slate-100 flex flex-wrap items-center justify-between gap-3"
            >
              <div>
                <div class="text-xs font-semibold text-slate-900 flex items-center gap-2">
                  {{ alert.storeName }} · {{ alert.slot.slotName }}
                  <span
                    class="px-2 py-0.5 rounded-full text-[10px] font-semibold"
                    :class="alert.rate >= 100 ? 'bg-rose-100 text-rose-700' : 'bg-amber-100 text-amber-700'"
                  >
                    满载 {{ alert.rate }}%
                  </span>
                  <span
                    v-if="alert.waitlistCount > 0"
                    class="px-2 py-0.5 rounded-full text-[10px] font-semibold bg-indigo-100 text-indigo-700"
                  >
                    {{ alert.waitlistCount }} 人候补中
                  </span>
                </div>
                <div class="text-[11px] text-slate-500 mt-0.5">
                  {{ alert.slot.slotDate }} {{ alert.slot.startTime }}-{{ alert.slot.endTime }} ·
                  DB 已约 {{ alert.slot.bookedCount }}/{{ alert.slot.totalCapacity }} ·
                  Redis 快照余量 {{ alert.slot.redisRemainSnapshot }}
                </div>
              </div>
              <div class="flex items-center gap-1.5">
                <button
                  @click="handleAdjust(alert.slot.id, -1)"
                  class="p-1.5 rounded-lg bg-white ring-1 ring-slate-200 text-slate-600 hover:bg-slate-100 cursor-pointer"
                  title="缩容 -1"
                >
                  <Minus class="w-3.5 h-3.5" />
                </button>
                <button
                  @click="handleAdjust(alert.slot.id, 1)"
                  class="px-3 py-1.5 rounded-lg bg-indigo-600 text-white text-xs font-medium hover:bg-indigo-700 cursor-pointer inline-flex items-center gap-1"
                >
                  <Plus class="w-3.5 h-3.5" /> +1 加号
                </button>
              </div>
            </div>
          </div>
        </div>

        <!-- 门店档案、UV 排行与批量放号 -->
        <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs">
          <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2 mb-4">
            <BarChart3 class="w-4 h-4 text-indigo-600" />
            连锁门店 HyperLogLog UV 排行与排班批量放号
          </h3>
          <div class="space-y-3">
            <div
              v-for="s in storeState.stores"
              :key="s.id"
              class="rounded-2xl border border-slate-100 bg-slate-50/70 p-3.5 flex flex-wrap items-center justify-between gap-3"
            >
              <div>
                <div class="text-xs font-semibold text-slate-900">
                  {{ s.name }}
                  <span class="font-mono text-[10px] text-slate-400 ml-1">{{ s.storeCode }}</span>
                </div>
                <div class="text-[11px] text-slate-500 mt-0.5">
                  日 UV <strong class="text-indigo-700">{{ s.dailyUv }}</strong> ·
                  7日合并 UV <strong class="text-slate-800">{{ s.periodUv }}</strong> ·
                  {{ s.businessHours }}
                </div>
              </div>
              <button
                @click="handleBatchRelease(s.id)"
                class="px-3 py-1.5 rounded-xl bg-slate-900 text-white text-xs font-medium hover:bg-emerald-600 transition cursor-pointer inline-flex items-center gap-1.5"
              >
                <CalendarPlus class="w-3.5 h-3.5" /> 一键幂等放号
              </button>
            </div>
          </div>
        </div>
      </div>

      <!-- 右侧：异常 Outbox 一键重投 + ShedLock 名额对账与 Redis 校准台 -->
      <div class="lg:col-span-5 space-y-6">
        <!-- 异常 Outbox 补偿台 -->
        <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs space-y-3.5">
          <div class="flex items-center justify-between">
            <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2">
              <AlertTriangle class="w-4 h-4 text-amber-500" />
              履约异常 Outbox 补偿后台
            </h3>
            <span class="text-[11px] text-slate-400">幂等消费 + 状态回查</span>
          </div>

          <div
            v-for="msg in storeState.failedOutboxMessages"
            :key="msg.id"
            class="rounded-2xl p-3.5 border text-xs space-y-1.5"
            :class="
              msg.status === 'FAILED'
                ? 'bg-amber-50/50 border-amber-200'
                : 'bg-emerald-50/50 border-emerald-200'
            "
          >
            <div class="flex items-center justify-between gap-2">
              <span class="font-mono font-semibold text-slate-800">{{ msg.msgKey }}</span>
              <span
                class="px-2 py-0.5 rounded-full text-[10px] font-semibold"
                :class="
                  msg.status === 'FAILED'
                    ? 'bg-rose-100 text-rose-700'
                    : 'bg-emerald-100 text-emerald-700'
                "
              >
                {{ msg.status }} (重试 {{ msg.retryCount }})
              </span>
            </div>
            <div class="text-[11px] text-slate-500 font-mono truncate">{{ msg.topic }}</div>
            <div class="text-[11px] text-slate-600">{{ msg.lastError }}</div>
            <div v-if="msg.status === 'FAILED'" class="pt-1 flex justify-end">
              <button
                @click="handleRetryMsg(msg.id)"
                class="px-3 py-1 rounded-lg bg-slate-900 text-white text-[11px] font-medium hover:bg-indigo-600 cursor-pointer inline-flex items-center gap-1"
              >
                <Send class="w-3 h-3" /> 一键人工重投
              </button>
            </div>
          </div>
        </div>

        <!-- ShedLock 名额对账与 Redis 漂移自愈台 -->
        <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs space-y-4">
          <div class="flex items-center justify-between">
            <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2">
              <Database class="w-4 h-4 text-indigo-600" />
              ShedLock 名额对账 & Redis 漂移自愈
            </h3>
          </div>

          <div class="flex flex-wrap gap-2">
            <button
              @click="handleReconcile('db')"
              class="px-3 py-2 rounded-xl bg-slate-900 text-white text-xs font-medium hover:bg-indigo-600 cursor-pointer inline-flex items-center gap-1.5"
            >
              <RefreshCw class="w-3.5 h-3.5" /> DB 账本对账
            </button>
            <button
              @click="handleReconcile('redis')"
              class="px-3 py-2 rounded-xl bg-indigo-600 text-white text-xs font-medium hover:bg-indigo-700 cursor-pointer inline-flex items-center gap-1.5"
            >
              <RefreshCw class="w-3.5 h-3.5" /> Redis 快照校准
            </button>
            <button
              @click="handleInjectDrift"
              class="px-3 py-2 rounded-xl bg-rose-50 text-rose-700 ring-1 ring-rose-200 text-xs font-medium hover:bg-rose-100 cursor-pointer inline-flex items-center gap-1.5"
            >
              <Bug class="w-3.5 h-3.5" /> 模拟 Redis 漂移
            </button>
          </div>

          <div class="space-y-2 max-h-56 overflow-y-auto">
            <div
              v-for="log in storeState.reconcileLogs"
              :key="log.id"
              class="rounded-xl bg-slate-50 p-3 border border-slate-100 text-[11px]"
            >
              <div class="flex items-center justify-between font-medium text-slate-800">
                <span>{{ log.storeName }} · {{ log.diffType }}</span>
                <span class="text-emerald-600">{{ log.repaired ? '已自动修复' : '待处理' }}</span>
              </div>
              <div class="text-slate-600 mt-0.5">{{ log.detail }}</div>
              <div class="text-slate-400 mt-0.5">{{ log.createTime }}</div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
