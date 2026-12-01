<script setup lang="ts">
import { ref, computed } from 'vue'
import {
  MapPin,
  Sparkles,
  Ticket,
  Clock,
  CheckCircle2,
  Flame,
  Calendar,
  QrCode,
  ShieldCheck,
  MessageSquare,
  RotateCcw,
  Users,
  Zap,
  Copy,
} from 'lucide-vue-next'
import { storeState, slotflowActions } from '../services/slotflowStore'
import QrVoucher from './QrVoucher.vue'
import type { EntitlementItem, PackageOffer, ReservationItem } from '../types/slotflow'

const emit = defineEmits<{
  (e: 'notify', msg: string, tone?: 'ok' | 'err'): void
  (e: 'jump-clerk', code: string): void
}>()

type SubTab = 'offers' | 'stores' | 'wallet' | 'waitlist'
const subTab = ref<SubTab>('stores')
const selectedStoreId = ref<number>(1)
const selectedEntitlementId = ref<number | null>(7002)
const onlyAvailable = ref(false)
const reserveMode = ref<'V2_REDIS_LUA' | 'V1_MYSQL_CAS'>('V2_REDIS_LUA')
const activeVoucherRsv = ref<ReservationItem | null>(null)
const commentingEntId = ref<number | null>(null)
const commentDraft = ref('')

const unusedEntitlements = computed(() =>
  storeState.entitlements.filter((e) => e.status === 'UNUSED'),
)

const filteredStores = computed(() => {
  const ent = selectedEntitlementId.value
    ? storeState.entitlements.find((e) => e.id === selectedEntitlementId.value)
    : null
  return storeState.stores
    .filter((s) => s.status === 1)
    .filter((s) => !ent || ent.applicableStoreIds.includes(s.id))
    .map((s) => {
      const sSlots = storeState.slots.filter((sl) => sl.storeId === s.id && sl.status === 1)
      const totalRemain = sSlots.reduce(
        (acc, sl) => acc + Math.max(0, sl.totalCapacity - sl.bookedCount),
        0,
      )
      return { ...s, totalRemain, slotCount: sSlots.length }
    })
    .filter((s) => !onlyAvailable.value || s.totalRemain > 0)
    .sort((a, b) => a.distanceKm - b.distanceKm)
})

const currentStore = computed(
  () => storeState.stores.find((s) => s.id === selectedStoreId.value) || storeState.stores[0],
)

const currentStoreSlots = computed(() =>
  storeState.slots
    .filter((sl) => sl.storeId === currentStore.value.id && sl.status === 1)
    .map((sl) => {
      const remain = Math.max(0, sl.totalCapacity - sl.bookedCount)
      const waitCount = storeState.waitlists.filter(
        (w) => w.slotId === sl.id && w.status === 'WAITING',
      ).length
      return { ...sl, remain, waitCount }
    }),
)

const myWaitlists = computed(() =>
  storeState.waitlists
    .filter((w) => w.userId === 100 || w.status === 'WAITING')
    .map((w) => {
      const queue = storeState.waitlists
        .filter((x) => x.slotId === w.slotId && x.status === 'WAITING')
        .sort((a, b) => a.joinTimeMillis - b.joinTimeMillis)
      const rank = w.status === 'WAITING' ? queue.findIndex((x) => x.id === w.id) + 1 : null
      return { ...w, rank, totalWaiting: queue.length }
    }),
)

const statusBadgeMap: Record<string, { label: string; cls: string }> = {
  UNUSED: { label: '待预约', cls: 'bg-emerald-50 text-emerald-700 ring-emerald-200' },
  WAITLISTED: { label: '候补排队中', cls: 'bg-amber-50 text-amber-700 ring-amber-200' },
  RESERVED: { label: '已预约待核销', cls: 'bg-indigo-50 text-indigo-700 ring-indigo-200' },
  VERIFIED: { label: '已到店核销', cls: 'bg-slate-100 text-slate-700 ring-slate-200' },
  REFUNDING: { label: '退款锁定中', cls: 'bg-rose-50 text-rose-700 ring-rose-200' },
  REFUNDED: { label: '已退款', cls: 'bg-slate-100 text-slate-500 ring-slate-200' },
  EXPIRED: { label: '已过期', cls: 'bg-slate-100 text-slate-400 ring-slate-200' },
}

function getActiveReservationForEntitlement(entId: number) {
  return storeState.reservations.find(
    (r) => r.entitlementId === entId && (r.status === 'RESERVED' || r.status === 'VERIFIED'),
  )
}

async function handleBuy(offer: PackageOffer) {
  try {
    const ent = await slotflowActions.purchasePackage(offer)
    selectedEntitlementId.value = ent.id
    emit('notify', `购券成功！已异步发放套餐券 ${ent.entitlementNo}，可直接预约门店`, 'ok')
    subTab.value = 'stores'
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleBook(slotId: number) {
  const entId = selectedEntitlementId.value || unusedEntitlements.value[0]?.id
  if (!entId) {
    emit('notify', '卡包中暂无「待预约」套餐券，请先前往“购券秒杀”购买一张套餐券', 'err')
    subTab.value = 'offers'
    return
  }
  try {
    const rsv = await slotflowActions.createReservation(
      entId,
      currentStore.value.id,
      slotId,
      reserveMode.value,
    )
    activeVoucherRsv.value = rsv
    selectedEntitlementId.value = unusedEntitlements.value[0]?.id ?? null
    emit('notify', `预约成功（${rsv.modeUsed}）！核销码：${rsv.verifyCode}`, 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleJoinWaitlist(slotId: number) {
  const entId = selectedEntitlementId.value || unusedEntitlements.value[0]?.id
  if (!entId) {
    emit('notify', '请先购券或释放一张「待预约」套餐券后再加入候补队列', 'err')
    subTab.value = 'offers'
    return
  }
  try {
    await slotflowActions.joinWaitlist(entId, currentStore.value.id, slotId)
    selectedEntitlementId.value = unusedEntitlements.value[0]?.id ?? null
    emit('notify', '已加入 Redis ZSet 候补队列！有人取消或总部加号将自动转正', 'ok')
    subTab.value = 'waitlist'
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleCancelRsv(rsv: ReservationItem) {
  try {
    await slotflowActions.cancelReservation(rsv.id, '顾客 H5 端自主取消')
    activeVoucherRsv.value = null
    emit('notify', '已取消预约并释放门店名额，系统已自动尝试顺延候补转正', 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleRefund(ent: EntitlementItem) {
  try {
    await slotflowActions.requestRefundForEntitlement(ent.id)
    activeVoucherRsv.value = null
    emit('notify', `退款已完成（防资损状态机校验通过）`, 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

async function handleCancelWaitlist(id: number) {
  try {
    await slotflowActions.cancelWaitlist(id)
    emit('notify', '已退出候补队列并恢复套餐券状态', 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

function handleSubmitComment(entId: number) {
  try {
    slotflowActions.submitComment(entId, commentDraft.value)
    commentDraft.value = ''
    commentingEntId.value = null
    emit('notify', '评价发布成功（已通过核销消费真实性校验）', 'ok')
  } catch (err: any) {
    emit('notify', err.message, 'err')
  }
}

function copyCode(code: string) {
  navigator.clipboard?.writeText(code)
  emit('notify', `已复制核销码 ${code}，可切至店员端直接核销`, 'ok')
}
</script>

<template>
  <div class="grid grid-cols-1 xl:grid-cols-12 gap-6 items-start">
    <!-- 左侧：精致 H5 手机交互容器 -->
    <div class="xl:col-span-5 flex justify-center">
      <div
        class="w-full max-w-[430px] rounded-[32px] bg-white phone-shadow overflow-hidden border border-slate-200/80 flex flex-col min-h-[730px]"
      >
        <!-- H5 顶部状态栏 + 标题 -->
        <div class="bg-gradient-to-br from-slate-900 via-slate-800 to-indigo-950 text-white px-5 pt-5 pb-4">
          <div class="flex items-center justify-between text-[11px] text-slate-300 mb-3">
            <span class="inline-flex items-center gap-1.5">
              <MapPin class="w-3.5 h-3.5 text-emerald-400" />
              上海 · 定位精度 15m (Redis GEO)
            </span>
            <span class="rounded-full bg-white/10 px-2 py-0.5 text-[10px] font-medium">
              Sa-Token 已登录 · 林晓敏
            </span>
          </div>
          <div class="flex items-end justify-between">
            <div>
              <h2 class="text-lg font-semibold tracking-tight">刻约 SlotFlow · 顾客端</h2>
              <p class="text-xs text-slate-300 mt-0.5">先买券后分时预约 · 随时退 · 约满自动候补</p>
            </div>
            <div class="text-right">
              <div class="text-[11px] text-slate-300">待约券</div>
              <div class="text-xl font-bold text-amber-300 leading-none mt-0.5">
                {{ unusedEntitlements.length }}
              </div>
            </div>
          </div>

          <!-- H5 内嵌导航胶囊 -->
          <div class="grid grid-cols-4 gap-1.5 bg-white/10 p-1 rounded-2xl mt-4 text-xs font-medium">
            <button
              v-for="item in [
                { key: 'offers', label: '购券秒杀' },
                { key: 'stores', label: '门店预约' },
                { key: 'wallet', label: '我的卡包' },
                { key: 'waitlist', label: '候补队列' },
              ]"
              :key="item.key"
              @click="subTab = item.key as SubTab"
              class="py-1.5 rounded-xl transition-all cursor-pointer"
              :class="
                subTab === item.key
                  ? 'bg-white text-slate-900 shadow-sm'
                  : 'text-slate-200 hover:bg-white/10'
              "
            >
              {{ item.label }}
            </button>
          </div>
        </div>

        <!-- H5 内容区 -->
        <div class="p-4 flex-1 overflow-y-auto space-y-3.5 bg-[#F8F9FB]">
          <!-- Tab 1: 购券秒杀 -->
          <template v-if="subTab === 'offers'">
            <div class="flex items-center justify-between">
              <span class="text-xs font-semibold text-slate-600 flex items-center gap-1">
                <Flame class="w-4 h-4 text-orange-500" /> 热门到店套餐（支持秒杀/随时退）
              </span>
              <span class="text-[11px] text-slate-400">Outbox 异步幂等发券</span>
            </div>

            <div
              v-for="offer in storeState.offers"
              :key="offer.goodsId"
              class="rounded-2xl bg-white p-4 ring-1 ring-slate-200/80 shadow-xs hover:ring-indigo-300 transition"
            >
              <div class="flex items-start justify-between gap-2">
                <span
                  class="inline-flex items-center gap-1 text-[10px] font-semibold px-2 py-0.5 rounded-full text-white bg-gradient-to-r"
                  :class="offer.gradient"
                >
                  <Sparkles class="w-3 h-3" /> {{ offer.tag }}
                </span>
                <span class="text-[11px] text-slate-400">余 {{ offer.remainingStock }} 份</span>
              </div>
              <h3 class="font-semibold text-slate-900 mt-2 text-[15px]">{{ offer.title }}</h3>
              <p class="text-xs text-slate-500 mt-1 leading-relaxed">{{ offer.subtitle }}</p>
              <div class="flex items-center justify-between mt-3 pt-3 border-t border-slate-100">
                <div class="flex items-baseline gap-1.5">
                  <span class="text-lg font-bold text-rose-600">¥{{ offer.price }}</span>
                  <span class="text-xs text-slate-400 line-through">¥{{ offer.originalPrice }}</span>
                </div>
                <button
                  @click="handleBuy(offer)"
                  class="px-3.5 py-1.5 rounded-xl bg-slate-900 text-white text-xs font-medium hover:bg-indigo-600 transition cursor-pointer"
                >
                  立即购券
                </button>
              </div>
            </div>
          </template>

          <!-- Tab 2: 附近门店 & 分时段预约 -->
          <template v-else-if="subTab === 'stores'">
            <!-- 选择使用的套餐券 & 压测模式切换 -->
            <div class="rounded-2xl bg-white p-3 ring-1 ring-slate-200/80 space-y-2.5">
              <div class="flex items-center justify-between gap-2">
                <label class="text-[11px] font-medium text-slate-500">选券过滤门店</label>
                <select
                  v-model="selectedEntitlementId"
                  class="text-xs bg-slate-50 border border-slate-200 rounded-lg px-2 py-1 text-slate-800 max-w-[230px]"
                >
                  <option :value="null">不限套餐券（查看全部门店）</option>
                  <option v-for="e in unusedEntitlements" :key="e.id" :value="e.id">
                    {{ e.goodsName.slice(0, 14) }}... ({{ e.entitlementNo.slice(-4) }})
                  </option>
                </select>
              </div>
              <div class="flex items-center justify-between text-[11px]">
                <label class="inline-flex items-center gap-1.5 text-slate-600 cursor-pointer">
                  <input type="checkbox" v-model="onlyAvailable" class="rounded text-indigo-600" />
                  仅看今日有空位
                </label>
                <div class="inline-flex items-center gap-1 bg-slate-100 p-0.5 rounded-lg">
                  <button
                    @click="reserveMode = 'V2_REDIS_LUA'"
                    class="px-2 py-0.5 rounded-md text-[10px] font-medium cursor-pointer transition"
                    :class="
                      reserveMode === 'V2_REDIS_LUA'
                        ? 'bg-indigo-600 text-white'
                        : 'text-slate-600'
                    "
                  >
                    V2 Lua
                  </button>
                  <button
                    @click="reserveMode = 'V1_MYSQL_CAS'"
                    class="px-2 py-0.5 rounded-md text-[10px] font-medium cursor-pointer transition"
                    :class="
                      reserveMode === 'V1_MYSQL_CAS'
                        ? 'bg-slate-800 text-white'
                        : 'text-slate-600'
                    "
                  >
                    V1 CAS
                  </button>
                </div>
              </div>
            </div>

            <!-- 附近门店卡片列表 -->
            <div class="space-y-2">
              <div
                v-for="s in filteredStores"
                :key="s.id"
                @click="selectedStoreId = s.id"
                class="rounded-2xl p-3.5 bg-white ring-1 transition cursor-pointer"
                :class="
                  selectedStoreId === s.id
                    ? 'ring-2 ring-indigo-600 shadow-sm'
                    : 'ring-slate-200/80 hover:ring-slate-300'
                "
              >
                <div class="flex items-start justify-between">
                  <div>
                    <div class="font-semibold text-sm text-slate-900 flex items-center gap-1.5">
                      {{ s.name }}
                      <span class="text-[10px] font-normal px-1.5 py-0.5 rounded bg-slate-100 text-slate-500">
                        {{ s.distanceKm }} km
                      </span>
                    </div>
                    <p class="text-[11px] text-slate-500 mt-0.5">{{ s.address }}</p>
                  </div>
                  <span
                    class="text-[11px] font-semibold px-2 py-0.5 rounded-full"
                    :class="
                      s.totalRemain > 0
                        ? 'bg-emerald-50 text-emerald-700'
                        : 'bg-amber-50 text-amber-700'
                    "
                  >
                    {{ s.totalRemain > 0 ? `余 ${s.totalRemain} 位` : '可候补' }}
                  </span>
                </div>
              </div>
            </div>

            <!-- 选中门店的分时段列表（动静分离缓存 + Pipeline 余量） -->
            <div class="rounded-2xl bg-white p-3.5 ring-1 ring-slate-200/80 space-y-2.5">
              <div class="flex items-center justify-between">
                <span class="text-xs font-semibold text-slate-800 flex items-center gap-1.5">
                  <Clock class="w-3.5 h-3.5 text-indigo-600" />
                  {{ currentStore.name }} · 可约时段
                </span>
                <span class="text-[10px] text-slate-400">
                  今日 HLL UV: {{ currentStore.dailyUv }}
                </span>
              </div>

              <div
                v-for="sl in currentStoreSlots"
                :key="sl.id"
                class="flex items-center justify-between p-2.5 rounded-xl bg-slate-50/90 border border-slate-100"
              >
                <div>
                  <div class="text-xs font-semibold text-slate-800 flex items-center gap-1.5">
                    {{ sl.slotName }}
                    <span class="text-[10px] font-normal text-slate-500">{{ sl.slotDate }}</span>
                  </div>
                  <div class="text-[11px] text-slate-500 mt-0.5">
                    {{ sl.startTime }} - {{ sl.endTime }} ·
                    <span :class="sl.remain > 0 ? 'text-emerald-600 font-medium' : 'text-rose-600 font-medium'">
                      剩余 {{ sl.remain }}/{{ sl.totalCapacity }}
                    </span>
                    <span v-if="sl.waitCount > 0" class="ml-1.5 text-amber-600">
                      ({{ sl.waitCount }}人候补中)
                    </span>
                  </div>
                </div>
                <button
                  v-if="sl.remain > 0"
                  @click="handleBook(sl.id)"
                  class="px-3 py-1.5 rounded-xl bg-indigo-600 text-white text-xs font-medium hover:bg-indigo-700 transition cursor-pointer"
                >
                  预约
                </button>
                <button
                  v-else
                  @click="handleJoinWaitlist(sl.id)"
                  class="px-3 py-1.5 rounded-xl bg-amber-500 text-white text-xs font-medium hover:bg-amber-600 transition cursor-pointer"
                >
                  加入候补
                </button>
              </div>
            </div>
          </template>

          <!-- Tab 3: 我的卡包 + BitMap 月度打卡 -->
          <template v-else-if="subTab === 'wallet'">
            <!-- Redis BitMap 月度打卡条 -->
            <div class="rounded-2xl bg-gradient-to-r from-indigo-600 to-violet-600 p-3.5 text-white">
              <div class="flex items-center justify-between">
                <span class="text-xs font-semibold flex items-center gap-1.5">
                  <Calendar class="w-4 h-4 text-indigo-200" />
                  本月到店核销打卡（Redis BitMap）
                </span>
                <span class="text-sm font-bold">{{ storeState.checkinDays.length }} 天</span>
              </div>
              <div class="flex flex-wrap gap-1 mt-2.5">
                <span
                  v-for="day in 15"
                  :key="day"
                  class="w-5 h-5 rounded-md text-[10px] flex items-center justify-center font-medium"
                  :class="
                    storeState.checkinDays.includes(day)
                      ? 'bg-emerald-400 text-slate-900 font-bold'
                      : 'bg-white/15 text-indigo-100'
                  "
                >
                  {{ day }}
                </span>
              </div>
            </div>

            <!-- 权益券列表 -->
            <div
              v-for="ent in storeState.entitlements"
              :key="ent.id"
              class="rounded-2xl bg-white p-3.5 ring-1 ring-slate-200/80 space-y-2.5"
            >
              <div class="flex items-start justify-between gap-2">
                <div>
                  <div class="text-xs font-semibold text-slate-900">{{ ent.goodsName }}</div>
                  <div class="text-[11px] text-slate-400 mt-0.5">
                    券号 {{ ent.entitlementNo }} · 有效期至 {{ ent.expireDate }}
                  </div>
                </div>
                <span
                  class="shrink-0 text-[10px] font-semibold px-2 py-0.5 rounded-full ring-1"
                  :class="statusBadgeMap[ent.status]?.cls"
                >
                  {{ statusBadgeMap[ent.status]?.label }}
                </span>
              </div>

              <!-- 关联预约摘要 -->
              <div
                v-if="getActiveReservationForEntitlement(ent.id)"
                class="rounded-xl bg-indigo-50/70 px-3 py-2 text-[11px] text-indigo-900 flex items-center justify-between"
              >
                <div>
                  <div class="font-medium">
                    {{ getActiveReservationForEntitlement(ent.id)?.storeName }} ·
                    {{ getActiveReservationForEntitlement(ent.id)?.slotStartTime }}
                  </div>
                  <div class="text-indigo-700 font-mono mt-0.5">
                    核销码：{{ getActiveReservationForEntitlement(ent.id)?.verifyCode }}
                  </div>
                </div>
                <button
                  @click="activeVoucherRsv = getActiveReservationForEntitlement(ent.id)!"
                  class="px-2.5 py-1 rounded-lg bg-indigo-600 text-white text-[11px] font-medium cursor-pointer flex items-center gap-1"
                >
                  <QrCode class="w-3.5 h-3.5" /> 凭证
                </button>
              </div>

              <!-- 操作栏 -->
              <div class="flex flex-wrap items-center gap-2 pt-1">
                <button
                  v-if="ent.status === 'UNUSED'"
                  @click="
                    selectedEntitlementId = ent.id;
                    subTab = 'stores'
                  "
                  class="px-3 py-1 rounded-lg bg-slate-900 text-white text-[11px] font-medium cursor-pointer"
                >
                  去预约门店
                </button>
                <button
                  v-if="ent.status !== 'REFUNDED' && ent.status !== 'EXPIRED'"
                  @click="handleRefund(ent)"
                  class="px-2.5 py-1 rounded-lg bg-rose-50 text-rose-700 ring-1 ring-rose-200 text-[11px] font-medium hover:bg-rose-100 cursor-pointer flex items-center gap-1"
                >
                  <RotateCcw class="w-3 h-3" />
                  {{ ent.status === 'VERIFIED' ? '测试防资损退款拦截' : '随时退' }}
                </button>
                <button
                  v-if="ent.status === 'VERIFIED' && !ent.commented"
                  @click="commentingEntId = ent.id"
                  class="px-2.5 py-1 rounded-lg bg-emerald-50 text-emerald-700 ring-1 ring-emerald-200 text-[11px] font-medium cursor-pointer flex items-center gap-1"
                >
                  <MessageSquare class="w-3 h-3" /> 去评价
                </button>
                <span v-if="ent.commented" class="text-[11px] text-emerald-600 flex items-center gap-1">
                  <CheckCircle2 class="w-3.5 h-3.5" /> 已评价：{{ ent.commentText }}
                </span>
              </div>

              <!-- 评价输入框 -->
              <div v-if="commentingEntId === ent.id" class="flex gap-2 pt-1">
                <input
                  v-model="commentDraft"
                  type="text"
                  placeholder="输入到店消费真实评价..."
                  class="flex-1 text-xs rounded-lg border border-slate-200 px-2.5 py-1.5"
                />
                <button
                  @click="handleSubmitComment(ent.id)"
                  class="px-3 py-1.5 rounded-lg bg-emerald-600 text-white text-xs font-medium cursor-pointer"
                >
                  发布
                </button>
              </div>
            </div>
          </template>

          <!-- Tab 4: 我的候补队列 -->
          <template v-else-if="subTab === 'waitlist'">
            <div class="text-xs text-slate-500 flex items-center justify-between">
              <span class="font-semibold text-slate-700 flex items-center gap-1.5">
                <Users class="w-4 h-4 text-amber-500" /> Redis ZSet FIFO 候补排队
              </span>
              <span class="text-[11px]">按毫秒时间戳 ZPOPMIN 转正</span>
            </div>

            <div
              v-for="w in myWaitlists"
              :key="w.id"
              class="rounded-2xl bg-white p-3.5 ring-1 ring-slate-200/80 space-y-2"
            >
              <div class="flex items-start justify-between">
                <div>
                  <div class="text-xs font-semibold text-slate-900">
                    {{ w.storeName }} · {{ w.slotDate }} {{ w.slotTimeLabel }}
                  </div>
                  <div class="text-[11px] text-slate-500 mt-0.5">
                    {{ w.userName }} · {{ w.goodsName }}
                  </div>
                </div>
                <span
                  class="text-[10px] font-semibold px-2 py-0.5 rounded-full"
                  :class="
                    w.status === 'WAITING'
                      ? 'bg-amber-50 text-amber-700'
                      : w.status === 'PROMOTED'
                        ? 'bg-emerald-50 text-emerald-700'
                        : 'bg-slate-100 text-slate-500'
                  "
                >
                  {{
                    w.status === 'WAITING'
                      ? `排队 #${w.rank} / ${w.totalWaiting}`
                      : w.status === 'PROMOTED'
                        ? '已自动转正'
                        : '已退出'
                  }}
                </span>
              </div>
              <div v-if="w.status === 'WAITING'" class="flex justify-end">
                <button
                  @click="handleCancelWaitlist(w.id)"
                  class="text-[11px] text-slate-500 hover:text-rose-600 cursor-pointer"
                >
                  退出候补
                </button>
              </div>
            </div>
          </template>
        </div>
      </div>
    </div>

    <!-- 右侧：预约凭证详情卡 + 面试联动剧本引导 -->
    <div class="xl:col-span-7 space-y-5">
      <!-- 预约核销二维码大卡片 -->
      <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs">
        <div class="flex items-center justify-between mb-4">
          <div>
            <h3 class="text-base font-semibold text-slate-900 flex items-center gap-2">
              <Ticket class="w-5 h-5 text-indigo-600" />
              当前生效预约凭证（扫码核销 / 取消释位联动）
            </h3>
            <p class="text-xs text-slate-500 mt-0.5">
              点击左侧任意预约“凭证”即可切换；支持一键跳转店员核销台验证核销闭环
            </p>
          </div>
          <span class="text-xs font-mono bg-slate-100 text-slate-600 px-2.5 py-1 rounded-lg">
            活跃预约：{{ storeState.reservations.filter((r) => r.status === 'RESERVED').length }} 笔
          </span>
        </div>

        <div
          v-if="activeVoucherRsv || storeState.reservations.find((r) => r.status === 'RESERVED')"
          class="rounded-2xl bg-gradient-to-br from-slate-50 to-indigo-50/40 p-5 border border-slate-200/70 flex flex-col sm:flex-row items-center gap-6"
        >
          <template
            v-for="rsv in [activeVoucherRsv || storeState.reservations.find((r) => r.status === 'RESERVED')!]"
            :key="rsv.id"
          >
            <div class="flex flex-col items-center shrink-0">
              <QrVoucher :code="rsv.verifyCode" :size="144" />
              <div class="mt-2 font-mono text-sm font-bold tracking-widest text-slate-900">
                {{ rsv.verifyCode }}
              </div>
              <button
                @click="copyCode(rsv.verifyCode)"
                class="mt-1 inline-flex items-center gap-1 text-[11px] text-indigo-600 hover:underline cursor-pointer"
              >
                <Copy class="w-3 h-3" /> 复制核销码
              </button>
            </div>

            <div class="flex-1 space-y-2 text-sm w-full">
              <div class="flex items-center justify-between gap-2">
                <span class="font-semibold text-slate-900 text-base">{{ rsv.goodsName }}</span>
                <span
                  class="text-xs font-semibold px-2.5 py-0.5 rounded-full"
                  :class="
                    rsv.status === 'RESERVED'
                      ? 'bg-indigo-100 text-indigo-700'
                      : rsv.status === 'VERIFIED'
                        ? 'bg-emerald-100 text-emerald-700'
                        : 'bg-slate-200 text-slate-600'
                  "
                >
                  {{ rsv.status }}
                </span>
              </div>
              <div class="grid grid-cols-2 gap-2 text-xs text-slate-600 pt-1">
                <div>门店：<span class="font-medium text-slate-900">{{ rsv.storeName }}</span></div>
                <div>日期：<span class="font-medium text-slate-900">{{ rsv.slotDate }}</span></div>
                <div>时段：<span class="font-medium text-slate-900">{{ rsv.slotStartTime }} - {{ rsv.slotEndTime }}</span></div>
                <div>来源：<span class="font-medium text-slate-900">{{ rsv.sourceType === 'WAITLIST_PROMOTE' ? '候补自动转正' : '直接预约' }} ({{ rsv.modeUsed }})</span></div>
              </div>

              <div v-if="rsv.status === 'RESERVED'" class="flex flex-wrap gap-2.5 pt-3">
                <button
                  @click="emit('jump-clerk', rsv.verifyCode)"
                  class="px-4 py-2 rounded-xl bg-slate-900 text-white text-xs font-medium hover:bg-indigo-600 transition cursor-pointer inline-flex items-center gap-1.5"
                >
                  <ShieldCheck class="w-4 h-4" /> 去店员核销台验证此码
                </button>
                <button
                  @click="handleCancelRsv(rsv)"
                  class="px-4 py-2 rounded-xl bg-white text-amber-700 ring-1 ring-amber-300 text-xs font-medium hover:bg-amber-50 transition cursor-pointer"
                >
                  取消预约并触发候补转正
                </button>
              </div>
            </div>
          </template>
        </div>
        <div v-else class="text-center py-8 text-sm text-slate-400">
          当前暂无待核销预约，请在左侧 H5 端选择门店时段完成预约。
        </div>
      </div>

      <!-- 面试现场推荐 3 步黄金演示剧本 -->
      <div class="rounded-3xl bg-white p-6 ring-1 ring-slate-200/80 shadow-xs">
        <h3 class="text-sm font-semibold text-slate-900 flex items-center gap-2 mb-3">
          <Zap class="w-4 h-4 text-amber-500" />
          面试官现场三端联动演示剧本（可直接点击体验）
        </h3>
        <div class="grid grid-cols-1 md:grid-cols-3 gap-3 text-xs">
          <div class="rounded-2xl bg-slate-50 p-3.5 border border-slate-100">
            <div class="font-semibold text-indigo-700 mb-1">剧本 1：约满候补自动转正</div>
            <p class="text-slate-600 leading-relaxed">
              万象城 18:30 黄金档已满(20/20)且有候补队首 #1。点击上方「取消预约」或去总部后台点「+1 加号」，立即见证 Redis ZSet <code class="font-mono">ZPOPMIN</code> 自动顺延转正！
            </p>
          </div>
          <div class="rounded-2xl bg-slate-50 p-3.5 border border-slate-100">
            <div class="font-semibold text-emerald-700 mb-1">剧本 2：跨店防错 + 防资损</div>
            <p class="text-slate-600 leading-relaxed">
              点「去店员核销台」，先切到「前滩太古里店员」扫万象城的码触发<strong>跨店拦截</strong>；切回「万象城店长」核销成功后再回卡包点退款，触发<strong>已核销禁退防资损</strong>！
            </p>
          </div>
          <div class="rounded-2xl bg-slate-50 p-3.5 border border-slate-100">
            <div class="font-semibold text-rose-700 mb-1">剧本 3：漂移注入 + 自动自愈</div>
            <p class="text-slate-600 leading-relaxed">
              前往「品牌总部后台」点击「模拟 Redis 漂移」再点「Redis 快照校准」，以及对失败 Outbox 点击「一键人工重投」，完整演示高可用运维闭环。
            </p>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
