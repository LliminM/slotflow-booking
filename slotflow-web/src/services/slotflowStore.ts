import { reactive, computed } from 'vue'
import type {
  DataMode,
  EntitlementItem,
  EventFeedItem,
  FailedOutboxItem,
  PackageOffer,
  ReconcileLogItem,
  ReservationItem,
  StoreItem,
  StoreSlotItem,
  VerificationFlowItem,
  WaitlistItem,
} from '../types/slotflow'

const todayIso = () => new Date().toISOString().slice(0, 10)
const plusDaysIso = (offset: number) => {
  const d = new Date()
  d.setDate(d.getDate() + offset)
  return d.toISOString().slice(0, 10)
}
const nowTimeStr = () => new Date().toTimeString().slice(0, 8)
const nowFullStr = () => {
  const d = new Date()
  return `${d.toISOString().slice(0, 10)} ${d.toTimeString().slice(0, 8)}`
}

export interface ApiConfig {
  mode: DataMode
  mobileBaseUrl: string
  adminBaseUrl: string
  mobileToken: string
  adminToken: string
}

async function apiRequest<T>(
  baseUrl: string,
  path: string,
  token: string,
  options: RequestInit = {},
): Promise<T> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...((options.headers as Record<string, string>) || {}),
  }
  if (token.trim()) {
    headers['Authorization'] = token.startsWith('Bearer ') ? token : `Bearer ${token}`
  }
  const resp = await fetch(`${baseUrl}${path}`, { ...options, headers })
  if (!resp.ok) {
    throw new Error(`HTTP ${resp.status}: ${resp.statusText}`)
  }
  const body = await resp.json()
  if (body && typeof body === 'object' && 'code' in body && body.code !== 200) {
    throw new Error(body.msg || body.message || '后端接口返回错误')
  }
  return (body && 'data' in body ? body.data : body) as T
}

function buildInitialState() {
  const d0 = todayIso()
  const d1 = plusDaysIso(1)

  const offers: PackageOffer[] = [
    {
      goodsId: 1001,
      title: '双人黑松露和牛寿喜烧套餐',
      subtitle: '含极上和牛拼盘 · 主厨前菜 · 手工甜品 · 随时退/过期自动退',
      price: 268,
      originalPrice: 458,
      tag: '周五晚热门秒杀',
      applicableStoreIds: [1, 2, 3],
      validDays: 30,
      cancelDeadlineMinutes: 120,
      remainingStock: 18,
      gradient: 'from-amber-500 via-orange-500 to-rose-500',
    },
    {
      goodsId: 1002,
      title: '60分钟经络芳疗 SPA 舒缓券',
      subtitle: '单人私密汤池包厢 · 进口精油任选 · 仅限旗舰店与太古里店',
      price: 199,
      originalPrice: 368,
      tag: '回头客 TOP1',
      applicableStoreIds: [1, 2],
      validDays: 45,
      cancelDeadlineMinutes: 60,
      remainingStock: 26,
      gradient: 'from-emerald-500 via-teal-500 to-cyan-600',
    },
    {
      goodsId: 1003,
      title: '亲子全天探索乐园一大一小通票',
      subtitle: '分时段限流保障体验 · 免费停车 3 小时 · 支持约满候补',
      price: 158,
      originalPrice: 240,
      tag: '周末必抢',
      applicableStoreIds: [1, 3],
      validDays: 60,
      cancelDeadlineMinutes: 180,
      remainingStock: 35,
      gradient: 'from-indigo-500 via-violet-500 to-fuchsia-500',
    },
  ]

  const stores: StoreItem[] = [
    {
      id: 1,
      storeCode: 'SF-SH-001',
      name: '万象城旗舰店',
      city: '上海',
      address: '闵行区吴中路 1599 号万象城 L4-408',
      phone: '021-6428-9901',
      distanceKm: 1.2,
      businessHours: '10:30 - 22:00',
      status: 1,
      dailyUv: 486,
      periodUv: 2890,
    },
    {
      id: 2,
      storeCode: 'SF-SH-002',
      name: '前滩太古里臻选店',
      city: '上海',
      address: '浦东新区东育路 500 号太古里石区 L3-12',
      phone: '021-5831-7712',
      distanceKm: 3.4,
      businessHours: '11:00 - 22:30',
      status: 1,
      dailyUv: 362,
      periodUv: 2145,
    },
    {
      id: 3,
      storeCode: 'SF-SH-003',
      name: '静安嘉里中心店',
      city: '上海',
      address: '静安区南京西路 1515 号北区 B1-20',
      phone: '021-6249-5508',
      distanceKm: 5.8,
      businessHours: '10:00 - 21:30',
      status: 1,
      dailyUv: 245,
      periodUv: 1580,
    },
  ]

  const slots: StoreSlotItem[] = [
    {
      id: 501,
      storeId: 1,
      slotDate: d0,
      slotName: '午市精选档',
      startTime: '12:00',
      endTime: '13:30',
      totalCapacity: 20,
      bookedCount: 16,
      status: 1,
      redisRemainSnapshot: 4,
    },
    {
      id: 502,
      storeId: 1,
      slotDate: d0,
      slotName: '晚市黄金档',
      startTime: '18:30',
      endTime: '20:00',
      totalCapacity: 20,
      bookedCount: 20,
      status: 1,
      redisRemainSnapshot: 0,
    },
    {
      id: 503,
      storeId: 1,
      slotDate: d0,
      slotName: '夜宵微醺档',
      startTime: '20:30',
      endTime: '22:00',
      totalCapacity: 15,
      bookedCount: 9,
      status: 1,
      redisRemainSnapshot: 6,
    },
    {
      id: 504,
      storeId: 2,
      slotDate: d0,
      slotName: '晚市黄金档',
      startTime: '18:30',
      endTime: '20:00',
      totalCapacity: 16,
      bookedCount: 14,
      status: 1,
      redisRemainSnapshot: 2,
    },
    {
      id: 505,
      storeId: 2,
      slotDate: d0,
      slotName: '夜间舒享档',
      startTime: '20:15',
      endTime: '21:45',
      totalCapacity: 12,
      bookedCount: 6,
      status: 1,
      redisRemainSnapshot: 6,
    },
    {
      id: 506,
      storeId: 3,
      slotDate: d0,
      slotName: '下午茶轻享档',
      startTime: '14:30',
      endTime: '16:30',
      totalCapacity: 18,
      bookedCount: 11,
      status: 1,
      redisRemainSnapshot: 7,
    },
    {
      id: 507,
      storeId: 1,
      slotDate: d1,
      slotName: '明日晚市黄金档',
      startTime: '18:30',
      endTime: '20:00',
      totalCapacity: 20,
      bookedCount: 18,
      status: 1,
      redisRemainSnapshot: 2,
    },
  ]

  const entitlements: EntitlementItem[] = [
    {
      id: 7001,
      entitlementNo: 'ENT20261201001',
      orderId: 9001,
      orderSn: 'ORD20261201001',
      goodsId: 1001,
      goodsName: '双人黑松露和牛寿喜烧套餐',
      applicableStoreIds: [1, 2, 3],
      status: 'RESERVED',
      expireDate: plusDaysIso(28),
      cancelDeadlineMinutes: 120,
    },
    {
      id: 7002,
      entitlementNo: 'ENT20261201002',
      orderId: 9002,
      orderSn: 'ORD20261201002',
      goodsId: 1002,
      goodsName: '60分钟经络芳疗 SPA 舒缓券',
      applicableStoreIds: [1, 2],
      status: 'UNUSED',
      expireDate: plusDaysIso(42),
      cancelDeadlineMinutes: 60,
    },
    {
      id: 7003,
      entitlementNo: 'ENT20261201003',
      orderId: 9003,
      orderSn: 'ORD20261201003',
      goodsId: 1003,
      goodsName: '亲子全天探索乐园一大一小通票',
      applicableStoreIds: [1, 3],
      status: 'VERIFIED',
      expireDate: plusDaysIso(55),
      cancelDeadlineMinutes: 180,
      commented: false,
    },
  ]

  const reservations: ReservationItem[] = [
    {
      id: 8001,
      reservationNo: 'RSV20261201001',
      entitlementId: 7001,
      userId: 100,
      userName: '林晓敏（当前顾客）',
      goodsName: '双人黑松露和牛寿喜烧套餐',
      storeId: 1,
      storeName: '万象城旗舰店',
      slotId: 502,
      slotDate: d0,
      slotStartTime: '18:30',
      slotEndTime: '20:00',
      verifyCode: 'SF8842K9A1',
      status: 'RESERVED',
      sourceType: 'DIRECT',
      modeUsed: 'V2_REDIS_LUA',
      createTime: `${d0} 11:20:14`,
    },
    {
      id: 8002,
      reservationNo: 'RSV20261201002',
      entitlementId: 7099,
      userId: 108,
      userName: '陈志远',
      goodsName: '双人黑松露和牛寿喜烧套餐',
      storeId: 2,
      storeName: '前滩太古里臻选店',
      slotId: 504,
      slotDate: d0,
      slotStartTime: '18:30',
      slotEndTime: '20:00',
      verifyCode: 'SF3390M2P7',
      status: 'RESERVED',
      sourceType: 'DIRECT',
      modeUsed: 'V2_REDIS_LUA',
      createTime: `${d0} 13:05:40`,
    },
  ]

  const waitlists: WaitlistItem[] = [
    {
      id: 6001,
      waitlistNo: 'WTL20261201001',
      entitlementId: 7088,
      userId: 109,
      userName: '周雨晴（候补队首 #1）',
      goodsName: '双人黑松露和牛寿喜烧套餐',
      storeId: 1,
      storeName: '万象城旗舰店',
      slotId: 502,
      slotDate: d0,
      slotTimeLabel: '18:30 - 20:00',
      status: 'WAITING',
      joinTimeMillis: Date.now() - 1800_000,
    },
  ]

  const verificationFlows: VerificationFlowItem[] = [
    {
      id: 3001,
      verifyFlowKey: 'VERIFY:7998',
      reservationId: 7998,
      entitlementId: 7003,
      storeId: 1,
      storeName: '万象城旗舰店',
      clerkName: '王思琪（万象城店长）',
      verifyCode: 'SF7712H0E4',
      goodsName: '亲子全天探索乐园一大一小通票',
      verifyTime: `${d0} 10:18:32`,
      remark: '顾客已到店扫码入场',
    },
  ]

  const failedOutboxMessages: FailedOutboxItem[] = [
    {
      id: 4001,
      msgKey: 'RSV_PRE_REMIND:8001',
      topic: 'FULFILLMENT_RESERVATION_PRE_REMIND_DELAY',
      bizId: '8001',
      status: 'FAILED',
      retryCount: 3,
      lastError: 'AmqpConnectException: broker transient timeout',
      createTime: `${d0} 17:30:02`,
    },
    {
      id: 4002,
      msgKey: 'WAITLIST_PROMOTE:ADMIN_EXPAND:502',
      topic: 'FULFILLMENT_WAITLIST_PROMOTE',
      bizId: '502',
      status: 'FAILED',
      retryCount: 2,
      lastError: 'SocketTimeoutException: callback 504',
      createTime: `${d0} 16:45:19`,
    },
  ]

  const reconcileLogs: ReconcileLogItem[] = [
    {
      id: 5001,
      storeName: '万象城旗舰店',
      slotId: 502,
      slotDate: d0,
      diffType: 'REDIS_REMAIN_DRIFT',
      expectedValue: 0,
      actualValue: 1,
      repaired: true,
      detail: 'ShedLock 巡检发现 Redis 余量漂移(1 -> 0)，已自动校准快照',
      createTime: `${d0} 18:05:00`,
    },
  ]

  const eventFeed: EventFeedItem[] = [
    {
      id: 1,
      time: nowTimeStr(),
      actor: '系统治理',
      title: 'SlotFlow 三端实时联动引擎已就绪',
      detail: '在顾客端购券/预约/候补/取消/退款，可在店员核销台与总部后台即时看到状态联动。',
      tone: 'indigo',
    },
  ]

  return {
    offers,
    stores,
    slots,
    entitlements,
    reservations,
    waitlists,
    verificationFlows,
    failedOutboxMessages,
    reconcileLogs,
    eventFeed,
    checkinDays: [1, 3, 6, 12, 18] as number[], // Redis BitMap 本月打卡日
    nextId: 10000,
  }
}

export const apiConfig = reactive<ApiConfig>({
  mode: 'demo',
  mobileBaseUrl: '/api/mobile',
  adminBaseUrl: '/api/admin',
  mobileToken: '',
  adminToken: '',
})

export const storeState = reactive(buildInitialState())

function pushEvent(
  actor: EventFeedItem['actor'],
  title: string,
  detail: string,
  tone: EventFeedItem['tone'],
) {
  storeState.eventFeed.unshift({
    id: ++storeState.nextId,
    time: nowTimeStr(),
    actor,
    title,
    detail,
    tone,
  })
  if (storeState.eventFeed.length > 20) {
    storeState.eventFeed.pop()
  }
}

function genVerifyCode() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'
  let out = 'SF'
  for (let i = 0; i < 8; i++) {
    out += chars[Math.floor(Math.random() * chars.length)]
  }
  return out
}

export const slotflowActions = {
  // 1. 顾客购券 -> 支付成功异步幂等发放套餐权益
  async purchasePackage(offer: PackageOffer): Promise<EntitlementItem> {
    if (offer.remainingStock <= 0) {
      throw new Error('该套餐库存已售罄')
    }
    offer.remainingStock -= 1
    const id = ++storeState.nextId
    const ent: EntitlementItem = {
      id,
      entitlementNo: `ENT${Date.now().toString().slice(-10)}`,
      orderId: id + 1000,
      orderSn: `ORD${Date.now().toString().slice(-10)}`,
      goodsId: offer.goodsId,
      goodsName: offer.title,
      applicableStoreIds: [...offer.applicableStoreIds],
      status: 'UNUSED',
      expireDate: plusDaysIso(offer.validDays),
      cancelDeadlineMinutes: offer.cancelDeadlineMinutes,
    }
    storeState.entitlements.unshift(ent)
    pushEvent(
      '顾客端',
      `购券成功 · 自动发放套餐权益 ${ent.entitlementNo}`,
      `已通过 Outbox 幂等发券（${offer.title}），当前状态 UNUSED，可立即预约门店时段。`,
      'emerald',
    )
    return ent
  },

  // 2. 顾客提交分时段预约（支持 V2_REDIS_LUA / V1_MYSQL_CAS）
  async createReservation(
    entitlementId: number,
    storeId: number,
    slotId: number,
    mode: 'V2_REDIS_LUA' | 'V1_MYSQL_CAS' = 'V2_REDIS_LUA',
  ): Promise<ReservationItem> {
    if (apiConfig.mode === 'live') {
      return apiRequest<ReservationItem>(
        apiConfig.mobileBaseUrl,
        '/fulfillment/reservations',
        apiConfig.mobileToken,
        {
          method: 'POST',
          body: JSON.stringify({ entitlementId, storeId, slotId, mode }),
        },
      )
    }

    const ent = storeState.entitlements.find((e) => e.id === entitlementId)
    if (!ent) throw new Error('套餐权益不存在')
    if (ent.status !== 'UNUSED') {
      throw new Error(`当前套餐券状态为 ${ent.status}，不可重复预约`)
    }
    if (!ent.applicableStoreIds.includes(storeId)) {
      throw new Error('该套餐券不适用于所选门店')
    }
    const slot = storeState.slots.find((s) => s.id === slotId && s.storeId === storeId)
    if (!slot || slot.status !== 1) throw new Error('所选时段已暂停开放')
    if (slot.bookedCount >= slot.totalCapacity) {
      throw new Error('该时段已约满，请点击加入 Redis ZSet 候补排队')
    }

    slot.bookedCount += 1
    slot.redisRemainSnapshot = Math.max(0, slot.totalCapacity - slot.bookedCount)
    ent.status = 'RESERVED'

    const store = storeState.stores.find((s) => s.id === storeId)!
    store.dailyUv += 1
    store.periodUv += 1

    const rsv: ReservationItem = {
      id: ++storeState.nextId,
      reservationNo: `RSV${Date.now().toString().slice(-10)}`,
      entitlementId: ent.id,
      userId: 100,
      userName: '林晓敏（当前顾客）',
      goodsName: ent.goodsName,
      storeId: store.id,
      storeName: store.name,
      slotId: slot.id,
      slotDate: slot.slotDate,
      slotStartTime: slot.startTime,
      slotEndTime: slot.endTime,
      verifyCode: genVerifyCode(),
      status: 'RESERVED',
      sourceType: 'DIRECT',
      modeUsed: mode,
      createTime: nowFullStr(),
    }
    storeState.reservations.unshift(rsv)

    pushEvent(
      '顾客端',
      `预约成功 [${mode}] · 核销码 ${rsv.verifyCode}`,
      `${store.name} ${slot.slotDate} ${slot.startTime}-${slot.endTime}，已写入预约提醒 + 爽约延迟 Outbox 消息。`,
      'indigo',
    )
    return rsv
  },

  // 3. 约满加入 Redis ZSet 候补排队
  async joinWaitlist(entitlementId: number, storeId: number, slotId: number): Promise<WaitlistItem> {
    if (apiConfig.mode === 'live') {
      return apiRequest<WaitlistItem>(
        apiConfig.mobileBaseUrl,
        '/fulfillment/waitlist',
        apiConfig.mobileToken,
        {
          method: 'POST',
          body: JSON.stringify({ entitlementId, storeId, slotId }),
        },
      )
    }

    const ent = storeState.entitlements.find((e) => e.id === entitlementId)
    if (!ent || ent.status !== 'UNUSED') {
      throw new Error('请选择一张「待预约(UNUSED)」套餐券加入候补')
    }
    if (!ent.applicableStoreIds.includes(storeId)) {
      throw new Error('该套餐券不适用于所选门店')
    }
    const slot = storeState.slots.find((s) => s.id === slotId && s.storeId === storeId)
    if (!slot) throw new Error('时段不存在')
    if (slot.bookedCount < slot.totalCapacity) {
      throw new Error('该时段仍有空位，请直接预约')
    }

    ent.status = 'WAITLISTED'
    const store = storeState.stores.find((s) => s.id === storeId)!
    const wl: WaitlistItem = {
      id: ++storeState.nextId,
      waitlistNo: `WTL${Date.now().toString().slice(-10)}`,
      entitlementId: ent.id,
      userId: 100,
      userName: '林晓敏（当前顾客）',
      goodsName: ent.goodsName,
      storeId: store.id,
      storeName: store.name,
      slotId: slot.id,
      slotDate: slot.slotDate,
      slotTimeLabel: `${slot.startTime} - ${slot.endTime}`,
      status: 'WAITING',
      joinTimeMillis: Date.now(),
    }
    storeState.waitlists.push(wl)
    const rank = storeState.waitlists
      .filter((w) => w.slotId === slot.id && w.status === 'WAITING')
      .sort((a, b) => a.joinTimeMillis - b.joinTimeMillis)
      .findIndex((w) => w.id === wl.id) + 1

    pushEvent(
      '顾客端',
      `已加入 Redis ZSet 候补队列（当前顺位 #${rank}）`,
      `${store.name} ${slot.slotName} 约满候补中，一旦有人取消或总部加号将按 ZPOPMIN 自动顺延转正。`,
      'amber',
    )
    return wl
  },

  // 4. 顾客取消候补
  async cancelWaitlist(waitlistId: number): Promise<void> {
    if (apiConfig.mode === 'live') {
      await apiRequest(
        apiConfig.mobileBaseUrl,
        `/fulfillment/waitlist/${waitlistId}/cancel`,
        apiConfig.mobileToken,
        { method: 'POST' },
      )
      return
    }
    const wl = storeState.waitlists.find((w) => w.id === waitlistId)
    if (!wl || wl.status !== 'WAITING') return
    wl.status = 'CANCELED'
    const ent = storeState.entitlements.find((e) => e.id === wl.entitlementId)
    if (ent && ent.status === 'WAITLISTED') {
      ent.status = 'UNUSED'
    }
    pushEvent('顾客端', `已退出候补排队 ${wl.waitlistNo}`, '已从 Redis ZSet 移除并恢复套餐券为 UNUSED。', 'amber')
  },

  // 5. 顾客自主取消预约 -> 释放名额 + 自动触发 ZPOPMIN 候补顺延转正
  async cancelReservation(reservationId: number, reason = '行程临时变动'): Promise<void> {
    if (apiConfig.mode === 'live') {
      await apiRequest(
        apiConfig.mobileBaseUrl,
        `/fulfillment/reservations/${reservationId}/cancel`,
        apiConfig.mobileToken,
        { method: 'POST', body: JSON.stringify({ reason }) },
      )
      return
    }

    const rsv = storeState.reservations.find((r) => r.id === reservationId)
    if (!rsv) throw new Error('预约记录不存在')
    if (rsv.status !== 'RESERVED') {
      throw new Error(`当前状态为 ${rsv.status}，无法取消`)
    }

    rsv.status = 'CANCELED'
    rsv.cancelReason = reason
    const ent = storeState.entitlements.find((e) => e.id === rsv.entitlementId)
    if (ent && ent.status === 'RESERVED') {
      ent.status = 'UNUSED'
    }
    const slot = storeState.slots.find((s) => s.id === rsv.slotId)
    if (slot && slot.bookedCount > 0) {
      slot.bookedCount -= 1
      slot.redisRemainSnapshot = Math.max(0, slot.totalCapacity - slot.bookedCount)
    }

    pushEvent(
      '顾客端',
      `已取消预约 ${rsv.reservationNo} 并释放名额`,
      `权益已恢复为 UNUSED，同时写入 Outbox 触发候补顺延转正。`,
      'amber',
    )

    // 模拟 Outbox -> MQ 消费自动触发 ZPOPMIN 候补转正
    if (slot) {
      this.promoteWaitlistForSlot(slot.id, '取消释位自动触发')
    }
  },

  // 6. 候补队列 ZPOPMIN 自动顺延转正
  promoteWaitlistForSlot(slotId: number, triggerLabel: string): ReservationItem | null {
    const slot = storeState.slots.find((s) => s.id === slotId)
    if (!slot || slot.status !== 1 || slot.bookedCount >= slot.totalCapacity) {
      return null
    }
    const waiters = storeState.waitlists
      .filter((w) => w.slotId === slotId && w.status === 'WAITING')
      .sort((a, b) => a.joinTimeMillis - b.joinTimeMillis)
    if (waiters.length === 0) {
      return null
    }

    const head = waiters[0]
    slot.bookedCount += 1
    slot.redisRemainSnapshot = Math.max(0, slot.totalCapacity - slot.bookedCount)
    head.status = 'PROMOTED'

    const ent = storeState.entitlements.find((e) => e.id === head.entitlementId)
    if (ent) {
      ent.status = 'RESERVED'
    }

    const store = storeState.stores.find((s) => s.id === slot.storeId)!
    const promotedRsv: ReservationItem = {
      id: ++storeState.nextId,
      reservationNo: `RSV${Date.now().toString().slice(-10)}`,
      entitlementId: head.entitlementId,
      userId: head.userId,
      userName: head.userName,
      goodsName: head.goodsName,
      storeId: store.id,
      storeName: store.name,
      slotId: slot.id,
      slotDate: slot.slotDate,
      slotStartTime: slot.startTime,
      slotEndTime: slot.endTime,
      verifyCode: genVerifyCode(),
      status: 'RESERVED',
      sourceType: 'WAITLIST_PROMOTE',
      modeUsed: 'V2_REDIS_LUA',
      createTime: nowFullStr(),
    }
    head.promotedReservationId = promotedRsv.id
    storeState.reservations.unshift(promotedRsv)

    pushEvent(
      '系统治理',
      `ZPOPMIN 候补自动转正成功！`,
      `[${triggerLabel}] ${head.userName} 已自动锁定 ${store.name} ${slot.slotName}，核销码 ${promotedRsv.verifyCode}。`,
      'emerald',
    )
    return promotedRsv
  },

  // 7. 顾客随时申请退款（防资损守卫：已核销拦截、已预约自动联动释位）
  async requestRefundForEntitlement(entitlementId: number): Promise<void> {
    const ent = storeState.entitlements.find((e) => e.id === entitlementId)
    if (!ent) throw new Error('套餐权益不存在')
    if (ent.status === 'VERIFIED') {
      throw new Error('【防资损拦截】该套餐券已到店核销，禁止申请退款！')
    }
    if (ent.status === 'REFUNDING' || ent.status === 'REFUNDED') {
      throw new Error('该套餐券已在退款流程中')
    }
    if (ent.status === 'RESERVED') {
      const rsv = storeState.reservations.find(
        (r) => r.entitlementId === ent.id && r.status === 'RESERVED',
      )
      if (rsv) {
        rsv.status = 'CANCELED'
        rsv.cancelReason = '申请退款联动自动取消'
        const slot = storeState.slots.find((s) => s.id === rsv.slotId)
        if (slot && slot.bookedCount > 0) {
          slot.bookedCount -= 1
          slot.redisRemainSnapshot = Math.max(0, slot.totalCapacity - slot.bookedCount)
          this.promoteWaitlistForSlot(slot.id, '退款联动释位')
        }
      }
    } else if (ent.status === 'WAITLISTED') {
      const wl = storeState.waitlists.find(
        (w) => w.entitlementId === ent.id && w.status === 'WAITING',
      )
      if (wl) wl.status = 'CANCELED'
    }
    ent.status = 'REFUNDED'
    pushEvent(
      '顾客端',
      `防资损退款完成 · ${ent.entitlementNo}`,
      '按 entitlementId 升序加分布式锁 -> 自动释放预约/候补 -> CAS 流转 REFUNDING -> REFUNDED，后续扫码将 100% 拒绝。',
      'rose',
    )
  },

  // 8. 顾客核销后发表评价（未核销强制拦截）
  submitComment(entitlementId: number, commentText: string): void {
    const ent = storeState.entitlements.find((e) => e.id === entitlementId)
    if (!ent) throw new Error('套餐权益不存在')
    if (ent.status !== 'VERIFIED') {
      throw new Error('【闭环拦截】到店套餐需在门店完成扫码核销消费后方可发表评价')
    }
    if (!commentText.trim()) throw new Error('请输入评价内容')
    ent.commented = true
    ent.commentText = commentText.trim()
    pushEvent('顾客端', `已发表核销真实评价`, `「${ent.goodsName}」：${ent.commentText}`, 'emerald')
  },

  // 9. 店员扫码/输码核销（强制门店隔离 + 四重防错 + BitMap 月度打卡）
  async verifyCodeByClerk(
    clerkBoundStoreId: number,
    clerkName: string,
    verifyCodeRaw: string,
    remark = '到店扫码核销',
  ): Promise<VerificationFlowItem> {
    const code = verifyCodeRaw.trim().toUpperCase()
    if (!code) throw new Error('请输入或扫描 10 位核销码')

    if (apiConfig.mode === 'live') {
      return apiRequest<VerificationFlowItem>(
        apiConfig.adminBaseUrl,
        '/shop/fulfillment/clerk/verify',
        apiConfig.adminToken,
        {
          method: 'POST',
          body: JSON.stringify({ verifyCode: code, storeId: clerkBoundStoreId, remark }),
        },
      )
    }

    const rsv = storeState.reservations.find((r) => r.verifyCode.toUpperCase() === code)
    if (!rsv) {
      throw new Error('核销失败：核销码不存在，请核对后重试')
    }
    // 第一重：严格门店隔离防跨店
    if (rsv.storeId !== clerkBoundStoreId) {
      throw new Error(
        `【跨店核销拦截】该预约属于「${rsv.storeName}」，当前账号仅限核销本门店预约！`,
      )
    }
    // 第二重：防重复/已取消核销
    if (rsv.status === 'VERIFIED') {
      throw new Error(`【防重复核销拦截】核销码 ${code} 已完成核销，唯一流水键 VERIFY:${rsv.id} 已存在！`)
    }
    if (rsv.status === 'CANCELED' || rsv.status === 'NO_SHOW') {
      throw new Error(`【状态拦截】该预约当前状态为 ${rsv.status}，禁止核销`)
    }
    // 第三重：关联权益防退款资损校验
    const ent = storeState.entitlements.find((e) => e.id === rsv.entitlementId)
    if (ent && (ent.status === 'REFUNDING' || ent.status === 'REFUNDED')) {
      throw new Error('【防资损拦截】关联套餐券已申请退款或已退款，禁止核销！')
    }

    // 权益锁外置 + 双状态机 CAS + 唯一核销流水
    rsv.status = 'VERIFIED'
    rsv.verifyTime = nowFullStr()
    if (ent) {
      ent.status = 'VERIFIED'
    }

    const flow: VerificationFlowItem = {
      id: ++storeState.nextId,
      verifyFlowKey: `VERIFY:${rsv.id}`,
      reservationId: rsv.id,
      entitlementId: rsv.entitlementId,
      storeId: rsv.storeId,
      storeName: rsv.storeName,
      clerkName,
      verifyCode: rsv.verifyCode,
      goodsName: rsv.goodsName,
      verifyTime: rsv.verifyTime,
      remark: remark || '到店扫码核销',
    }
    storeState.verificationFlows.unshift(flow)

    // Redis BitMap 月度打卡
    const dayOfMonth = new Date().getDate()
    if (rsv.userId === 100 && !storeState.checkinDays.includes(dayOfMonth)) {
      storeState.checkinDays.push(dayOfMonth)
      storeState.checkinDays.sort((a, b) => a - b)
    }

    pushEvent(
      '店员端',
      `核销成功 · 生成唯一流水 ${flow.verifyFlowKey}`,
      `${clerkName} 核销了「${rsv.goodsName}」，订单联动完成并写入 Redis BitMap 月度打卡。`,
      'emerald',
    )
    return flow
  },

  // 10. 总部后台：调整时段容量（扩容自动触发候补转正）
  async adjustSlotCapacity(slotId: number, delta: number): Promise<void> {
    const slot = storeState.slots.find((s) => s.id === slotId)
    if (!slot) throw new Error('时段不存在')
    const newCap = slot.totalCapacity + delta
    if (newCap < slot.bookedCount) {
      throw new Error(`不可将总容量(${newCap})缩减至小于已预约数(${slot.bookedCount})`)
    }

    if (apiConfig.mode === 'live') {
      await apiRequest(
        apiConfig.adminBaseUrl,
        `/shop/fulfillment/slot/${slotId}/adjust`,
        apiConfig.adminToken,
        { method: 'PUT', body: JSON.stringify({ totalCapacity: newCap, status: slot.status }) },
      )
      return
    }

    slot.totalCapacity = newCap
    slot.redisRemainSnapshot = Math.max(0, slot.totalCapacity - slot.bookedCount)
    const store = storeState.stores.find((s) => s.id === slot.storeId)
    pushEvent(
      '总部后台',
      `调整排班容量：${store?.name} ${slot.slotName} -> ${newCap} 席`,
      `已同步刷新 Redis 余量快照，${delta > 0 ? '检测并触发候补队列顺延转正' : '完成缩容校验'}。`,
      'indigo',
    )
    if (delta > 0) {
      for (let i = 0; i < delta; i++) {
        this.promoteWaitlistForSlot(slot.id, '总部临时加号自动触发')
      }
    }
  },

  // 11. 总部后台：一键批量放号（明日新时段）
  async batchReleaseSlots(storeId: number): Promise<number> {
    const store = storeState.stores.find((s) => s.id === storeId)
    if (!store) throw new Error('门店不存在')
    const targetDate = plusDaysIso(2)
    const exists = storeState.slots.some(
      (s) => s.storeId === storeId && s.slotDate === targetDate,
    )
    if (exists) {
      throw new Error(`${store.name} 在 ${targetDate} 已放过号（uk_store_date_slot 幂等拦截）`)
    }
    const newSlots: StoreSlotItem[] = [
      {
        id: ++storeState.nextId,
        storeId,
        slotDate: targetDate,
        slotName: '午市精选档',
        startTime: '12:00',
        endTime: '13:30',
        totalCapacity: 20,
        bookedCount: 0,
        status: 1,
        redisRemainSnapshot: 20,
      },
      {
        id: ++storeState.nextId,
        storeId,
        slotDate: targetDate,
        slotName: '晚市黄金档',
        startTime: '18:30',
        endTime: '20:00',
        totalCapacity: 20,
        bookedCount: 0,
        status: 1,
        redisRemainSnapshot: 20,
      },
    ]
    storeState.slots.push(...newSlots)
    pushEvent(
      '总部后台',
      `批量放号成功 · ${store.name} (${targetDate})`,
      `幂等生成 ${newSlots.length} 个时段并预热 Redis 剩余名额快照。`,
      'emerald',
    )
    return newSlots.length
  },

  // 12. 总部运维：一键重投失败 Outbox 消息
  async retryOutboxMessage(messageId: number): Promise<void> {
    if (apiConfig.mode === 'live') {
      await apiRequest(
        apiConfig.adminBaseUrl,
        `/shop/fulfillment/ops/messages/${messageId}/retry`,
        apiConfig.adminToken,
        { method: 'POST' },
      )
      return
    }
    const msg = storeState.failedOutboxMessages.find((m) => m.id === messageId)
    if (!msg) return
    msg.status = 'SENT'
    msg.retryCount += 1
    msg.lastError = '已人工重投并由幂等消费者确认 ACK'
    pushEvent(
      '总部后台',
      `人工重投 Outbox 成功 · ${msg.msgKey}`,
      `主题 ${msg.topic} 已重新投递至 RabbitMQ，消费端状态回查保护生效。`,
      'emerald',
    )
  },

  // 13. 总部运维：手动触发 DB 名额对账 / Redis 漂移校准
  async triggerReconcile(kind: 'db' | 'redis'): Promise<string> {
    if (apiConfig.mode === 'live') {
      const path = kind === 'db' ? '/shop/fulfillment/ops/reconcile/db' : '/shop/fulfillment/ops/reconcile/redis'
      const res = await apiRequest<{ checkedSlotCount: number; mismatchCount: number; repairedCount: number }>(
        apiConfig.adminBaseUrl,
        path,
        apiConfig.adminToken,
        { method: 'POST' },
      )
      return `巡检 ${res.checkedSlotCount} 个时段，发现差异 ${res.mismatchCount} 处，已修复 ${res.repairedCount} 处`
    }

    let mismatch = 0
    for (const slot of storeState.slots) {
      const expectedRemain = Math.max(0, slot.totalCapacity - slot.bookedCount)
      if (kind === 'redis' && slot.redisRemainSnapshot !== expectedRemain) {
        mismatch++
        const oldVal = slot.redisRemainSnapshot
        slot.redisRemainSnapshot = expectedRemain
        storeState.reconcileLogs.unshift({
          id: ++storeState.nextId,
          storeName: storeState.stores.find((s) => s.id === slot.storeId)?.name || `#${slot.storeId}`,
          slotId: slot.id,
          slotDate: slot.slotDate,
          diffType: 'REDIS_REMAIN_DRIFT',
          expectedValue: expectedRemain,
          actualValue: oldVal,
          repaired: true,
          detail: `人工触发 Redis 校准：${oldVal} -> ${expectedRemain}`,
          createTime: nowFullStr(),
        })
      }
    }

    if (mismatch === 0) {
      storeState.reconcileLogs.unshift({
        id: ++storeState.nextId,
        storeName: '全部在营门店',
        slotId: 0,
        slotDate: todayIso(),
        diffType: kind === 'db' ? 'DB_BOOKED_MISMATCH' : 'REDIS_REMAIN_DRIFT',
        expectedValue: storeState.slots.length,
        actualValue: storeState.slots.length,
        repaired: true,
        detail: `${kind === 'db' ? 'DB 有效预约账本对账' : 'Redis 余量快照校准'}完成：巡检 ${storeState.slots.length} 个时段，0 差异`,
        createTime: nowFullStr(),
      })
    }

    const summary = `${kind === 'db' ? 'DB 内部名额对账' : 'Redis 快照校准'}完成：共巡检 ${storeState.slots.length} 个时段，自动修复 ${mismatch} 处漂移`
    pushEvent('总部后台', summary, '已落库 shop_slot_reconcile_log 审计记录。', 'indigo')
    return summary
  },

  // 故意制造一次 Redis 漂移供面试演示自动校准
  injectRedisDriftForDemo(): void {
    const target = storeState.slots[0]
    if (!target) return
    target.redisRemainSnapshot = target.totalCapacity + 7
    pushEvent(
      '系统治理',
      `已注入模拟故障：时段 #${target.id} Redis 快照漂移`,
      `DB 实际余量 ${target.totalCapacity - target.bookedCount}，Redis 快照被篡改为 ${target.redisRemainSnapshot}，可点击「Redis 快照校准」验证自动自愈。`,
      'rose',
    )
  },
}

export const dashboardMetrics = computed(() => {
  const totalCap = storeState.slots.reduce((sum, s) => sum + s.totalCapacity, 0)
  const totalBooked = storeState.slots.reduce((sum, s) => sum + s.bookedCount, 0)
  const totalEnts = storeState.entitlements.length
  const verifiedEnts = storeState.entitlements.filter((e) => e.status === 'VERIFIED').length
  const totalDailyUv = storeState.stores.reduce((sum, s) => sum + s.dailyUv, 0)
  const totalPeriodUv = storeState.stores.reduce((sum, s) => sum + s.periodUv, 0)
  const occupancyRate = totalCap > 0 ? Math.round((totalBooked / totalCap) * 1000) / 10 : 0
  const verifyRate = totalEnts > 0 ? Math.round((verifiedEnts / totalEnts) * 1000) / 10 : 0

  const hotAlerts = storeState.slots
    .map((slot) => {
      const remain = Math.max(0, slot.totalCapacity - slot.bookedCount)
      const rate = slot.totalCapacity > 0 ? Math.round((slot.bookedCount / slot.totalCapacity) * 1000) / 10 : 0
      const waitlistCount = storeState.waitlists.filter(
        (w) => w.slotId === slot.id && w.status === 'WAITING',
      ).length
      const store = storeState.stores.find((s) => s.id === slot.storeId)
      return { slot, storeName: store?.name || `#${slot.storeId}`, remain, rate, waitlistCount }
    })
    .filter((item) => item.rate >= 80 || item.remain <= 2)
    .sort((a, b) => b.rate - a.rate)

  return {
    totalCap,
    totalBooked,
    occupancyRate,
    verifyRate,
    totalDailyUv,
    totalPeriodUv,
    verifiedFlowsCount: storeState.verificationFlows.length,
    waitingCount: storeState.waitlists.filter((w) => w.status === 'WAITING').length,
    hotAlerts,
  }
})
