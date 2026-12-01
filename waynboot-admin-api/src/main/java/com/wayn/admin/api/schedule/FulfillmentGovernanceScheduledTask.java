package com.wayn.admin.api.schedule;

import com.wayn.domain.api.fulfillment.service.IPackageEntitlementService;
import com.wayn.domain.api.fulfillment.service.IStoreSlotAdminService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * SlotFlow 履约治理定时任务（由 ShedLock 保证多实例互斥调度）。
 */
@Slf4j
@Component
@AllArgsConstructor
public class FulfillmentGovernanceScheduledTask {

    private static final int AUTO_RELEASE_DAYS_AHEAD = 7;
    private static final int EXPIRE_BATCH_LIMIT = 500;

    private final IStoreSlotAdminService storeSlotAdminService;
    private final IPackageEntitlementService packageEntitlementService;

    /**
     * 每日凌晨 00:05 自动为所有营业门店生成未来 7 天时段容量池并预热 Redis 余量快照。
     */
    @Scheduled(cron = "${slotflow.schedule.slot-auto-release.cron:0 5 0 * * *}")
    @SchedulerLock(name = "slotflowAutoReleaseSlotsJob", lockAtMostFor = "PT15M", lockAtLeastFor = "PT30S")
    public void autoReleaseFutureSlots() {
        int created = storeSlotAdminService.releaseFutureSlotsForAllStores(AUTO_RELEASE_DAYS_AHEAD);
        log.info("slotflow_auto_release_slots_done daysAhead={} created={}", AUTO_RELEASE_DAYS_AHEAD, created);
    }

    /**
     * 每 30 分钟巡检已超期但未使用的套餐权益，CAS 流转为 EXPIRED。
     */
    @Scheduled(cron = "${slotflow.schedule.entitlement-expire.cron:0 */30 * * * *}")
    @SchedulerLock(name = "slotflowExpireEntitlementsJob", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void expireOverdueEntitlements() {
        int expired = packageEntitlementService.expireOverdueEntitlements(EXPIRE_BATCH_LIMIT);
        log.info("slotflow_expire_entitlements_done expired={}", expired);
    }
}
