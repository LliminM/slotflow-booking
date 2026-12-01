package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.response.EntitlementResVO;
import com.wayn.domain.api.fulfillment.service.IPackageEntitlementService;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 顾客套餐卡包（权益中心）查询与过期自动巡检服务实现。
 */
@Slf4j
@Service
@AllArgsConstructor
public class PackageEntitlementServiceImpl implements IPackageEntitlementService {

    private static final int DEFAULT_EXPIRE_BATCH_LIMIT = 500;

    private final ShopPackageEntitlementMapper entitlementMapper;
    private final ShopReservationMapper reservationMapper;
    private final ShopStoreMapper storeMapper;
    private final EntitlementStateMachine entitlementStateMachine;

    @Override
    public IPage<EntitlementResVO> listUserEntitlements(Page<EntitlementResVO> page, Long userId, String status) {
        Page<ShopPackageEntitlement> entityPage = new Page<>(page.getCurrent(), page.getSize());
        Page<ShopPackageEntitlement> dbPage = entitlementMapper.selectPage(entityPage,
                Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                        .eq(ShopPackageEntitlement::getUserId, userId)
                        .eq(StringUtils.isNotBlank(status), ShopPackageEntitlement::getStatus, status)
                        .orderByDesc(ShopPackageEntitlement::getCreateTime));

        Page<EntitlementResVO> resPage = new Page<>(dbPage.getCurrent(), dbPage.getSize(), dbPage.getTotal());
        List<ShopPackageEntitlement> records = dbPage.getRecords();
        if (CollectionUtils.isEmpty(records)) {
            resPage.setRecords(Collections.emptyList());
            return resPage;
        }

        List<Long> entitlementIds = records.stream().map(ShopPackageEntitlement::getId).toList();
        Map<Long, ShopReservation> activeReservationMap = loadLatestReservations(entitlementIds);
        Map<Long, ShopStore> storeMap = loadStoreMap(activeReservationMap.values());

        List<EntitlementResVO> vos = records.stream()
                .map(ent -> toResVO(ent, activeReservationMap.get(ent.getId()), storeMap))
                .toList();
        resPage.setRecords(vos);
        return resPage;
    }

    @Override
    public EntitlementResVO getUserEntitlementDetail(Long userId, Long entitlementId) {
        ShopPackageEntitlement entitlement = entitlementMapper.selectById(entitlementId);
        if (entitlement == null || !Objects.equals(entitlement.getUserId(), userId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "套餐券不存在或无权查看");
        }
        Map<Long, ShopReservation> reservationMap = loadLatestReservations(List.of(entitlementId));
        Map<Long, ShopStore> storeMap = loadStoreMap(reservationMap.values());
        return toResVO(entitlement, reservationMap.get(entitlementId), storeMap);
    }

    @Override
    public int expireOverdueEntitlements(int limit) {
        int safeLimit = limit <= 0 ? DEFAULT_EXPIRE_BATCH_LIMIT : Math.min(limit, 2000);
        Date now = new Date();
        List<ShopPackageEntitlement> overdueList = entitlementMapper.selectList(
                Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                        .eq(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.UNUSED.getCode())
                        .lt(ShopPackageEntitlement::getExpireTime, now)
                        .last("limit " + safeLimit));
        if (CollectionUtils.isEmpty(overdueList)) {
            return 0;
        }
        int expiredCount = 0;
        for (ShopPackageEntitlement entitlement : overdueList) {
            LambdaUpdateWrapper<ShopPackageEntitlement> wrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                    .eq(ShopPackageEntitlement::getId, entitlement.getId())
                    .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.EXPIRED.getCode())
                    .set(ShopPackageEntitlement::getUpdateTime, now);
            entitlementStateMachine.applyExpectedStatus(wrapper, EntitlementStatusEnum.UNUSED);
            if (entitlementMapper.update(null, wrapper) == 1) {
                expiredCount++;
            }
        }
        if (expiredCount > 0) {
            log.info("定时过期巡检完成, scanned={}, expired={}", overdueList.size(), expiredCount);
        }
        return expiredCount;
    }

    private Map<Long, ShopReservation> loadLatestReservations(List<Long> entitlementIds) {
        if (CollectionUtils.isEmpty(entitlementIds)) {
            return Collections.emptyMap();
        }
        List<ShopReservation> reservations = reservationMapper.selectList(
                Wrappers.lambdaQuery(ShopReservation.class)
                        .in(ShopReservation::getEntitlementId, entitlementIds)
                        .in(ShopReservation::getStatus, List.of(
                                ReservationStatusEnum.RESERVED.getCode(),
                                ReservationStatusEnum.VERIFIED.getCode()))
                        .orderByDesc(ShopReservation::getCreateTime));
        return reservations.stream()
                .collect(Collectors.toMap(ShopReservation::getEntitlementId, Function.identity(),
                        (first, ignored) -> first));
    }

    private Map<Long, ShopStore> loadStoreMap(java.util.Collection<ShopReservation> reservations) {
        if (CollectionUtils.isEmpty(reservations)) {
            return Collections.emptyMap();
        }
        List<Long> storeIds = reservations.stream()
                .map(ShopReservation::getStoreId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (CollectionUtils.isEmpty(storeIds)) {
            return Collections.emptyMap();
        }
        return storeMapper.selectBatchIds(storeIds).stream()
                .collect(Collectors.toMap(ShopStore::getId, Function.identity(), (first, ignored) -> first));
    }

    private EntitlementResVO toResVO(ShopPackageEntitlement ent, ShopReservation reservation,
                                     Map<Long, ShopStore> storeMap) {
        EntitlementResVO vo = new EntitlementResVO();
        vo.setId(ent.getId());
        vo.setEntitlementNo(ent.getEntitlementNo());
        vo.setOrderId(ent.getOrderId());
        vo.setOrderSn(ent.getOrderSn());
        vo.setGoodsId(ent.getGoodsId());
        vo.setGoodsName(ent.getGoodsName());
        vo.setApplicableStoreIds(ent.getApplicableStoreIds());
        vo.setCancelDeadlineMinutes(ent.getCancelDeadlineMinutes());
        vo.setNoShowGraceMinutes(ent.getNoShowGraceMinutes());
        vo.setStatus(ent.getStatus());
        EntitlementStatusEnum statusEnum = EntitlementStatusEnum.fromCode(ent.getStatus());
        vo.setStatusDesc(statusEnum == null ? ent.getStatus() : statusEnum.getDesc());
        vo.setExpireTime(ent.getExpireTime());
        vo.setCreateTime(ent.getCreateTime());

        if (reservation != null) {
            vo.setActiveReservationId(reservation.getId());
            vo.setReservationNo(reservation.getReservationNo());
            vo.setStoreId(reservation.getStoreId());
            ShopStore store = storeMap.get(reservation.getStoreId());
            vo.setStoreName(store == null ? null : store.getName());
            vo.setSlotDate(reservation.getSlotDate());
            vo.setSlotStartTime(reservation.getSlotStartTime());
            vo.setSlotEndTime(reservation.getSlotEndTime());
            vo.setVerifyCode(reservation.getVerifyCode());
            vo.setReservationStatus(reservation.getStatus());
        }
        return vo;
    }
}
