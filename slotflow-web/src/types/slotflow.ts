export type RoleTab = 'customer' | 'clerk' | 'admin'
export type DataMode = 'demo' | 'live'

export type EntitlementStatus =
  | 'UNUSED'
  | 'WAITLISTED'
  | 'RESERVED'
  | 'VERIFIED'
  | 'REFUNDING'
  | 'REFUNDED'
  | 'EXPIRED'

export type ReservationStatus = 'RESERVED' | 'CANCELED' | 'VERIFIED' | 'NO_SHOW'

export interface PackageOffer {
  goodsId: number
  title: string
  subtitle: string
  price: number
  originalPrice: number
  tag: string
  applicableStoreIds: number[]
  validDays: number
  cancelDeadlineMinutes: number
  remainingStock: number
  gradient: string
}

export interface StoreItem {
  id: number
  storeCode: string
  name: string
  city: string
  address: string
  phone: string
  distanceKm: number
  businessHours: string
  status: number // 1=营业 0=停业
  dailyUv: number
  periodUv: number
}

export interface StoreSlotItem {
  id: number
  storeId: number
  slotDate: string
  slotName: string
  startTime: string
  endTime: string
  totalCapacity: number
  bookedCount: number
  status: number
  redisRemainSnapshot: number
}

export interface EntitlementItem {
  id: number
  entitlementNo: string
  orderId: number
  orderSn: string
  goodsId: number
  goodsName: string
  applicableStoreIds: number[]
  status: EntitlementStatus
  expireDate: string
  cancelDeadlineMinutes: number
  commented?: boolean
  commentText?: string
}

export interface ReservationItem {
  id: number
  reservationNo: string
  entitlementId: number
  userId: number
  userName: string
  goodsName: string
  storeId: number
  storeName: string
  slotId: number
  slotDate: string
  slotStartTime: string
  slotEndTime: string
  verifyCode: string
  status: ReservationStatus
  sourceType: 'DIRECT' | 'WAITLIST_PROMOTE'
  modeUsed: 'V2_REDIS_LUA' | 'V1_MYSQL_CAS' | 'V2_FALLBACK_MYSQL'
  createTime: string
  verifyTime?: string
  cancelReason?: string
}

export interface WaitlistItem {
  id: number
  waitlistNo: string
  entitlementId: number
  userId: number
  userName: string
  goodsName: string
  storeId: number
  storeName: string
  slotId: number
  slotDate: string
  slotTimeLabel: string
  status: 'WAITING' | 'PROMOTED' | 'CANCELED' | 'EXPIRED'
  joinTimeMillis: number
  promotedReservationId?: number
}

export interface VerificationFlowItem {
  id: number
  verifyFlowKey: string
  reservationId: number
  entitlementId: number
  storeId: number
  storeName: string
  clerkName: string
  verifyCode: string
  goodsName: string
  verifyTime: string
  remark: string
}

export interface FailedOutboxItem {
  id: number
  msgKey: string
  topic: string
  bizId: string
  status: 'FAILED' | 'SENT'
  retryCount: number
  lastError: string
  createTime: string
}

export interface ReconcileLogItem {
  id: number
  storeName: string
  slotId: number
  slotDate: string
  diffType: 'DB_BOOKED_MISMATCH' | 'REDIS_REMAIN_DRIFT'
  expectedValue: number
  actualValue: number
  repaired: boolean
  detail: string
  createTime: string
}

export interface EventFeedItem {
  id: number
  time: string
  actor: '顾客端' | '店员端' | '总部后台' | '系统治理'
  title: string
  detail: string
  tone: 'emerald' | 'indigo' | 'amber' | 'rose'
}
