package com.wayn.domain.fulfillment.service.impl;

import com.alibaba.fastjson.JSONObject;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.service.IFulfillmentNotifyService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * 履约异步提醒处理服务实现。
 * 核心防御：消费者投递预约成功/候补转正/临近到店提醒前，强制回查预约单与权益当前最新状态，
 * 若顾客中途已取消、已退款或已核销，直接丢弃本次提醒，杜绝脏通知。
 */
@Slf4j
@Service
@AllArgsConstructor
public class FulfillmentNotifyServiceImpl implements IFulfillmentNotifyService {

    private static final Set<String> REQUIRE_ACTIVE_RESERVATION_EVENTS = Set.of(
            "RESERVATION_CREATED",
            "RESERVATION_WAITLIST_PROMOTED",
            "RESERVATION_PRE_REMIND"
    );

    private static final Set<String> INVALID_ENTITLEMENT_STATUSES = Set.of(
            EntitlementStatusEnum.REFUNDING.getCode(),
            EntitlementStatusEnum.REFUNDED.getCode(),
            EntitlementStatusEnum.EXPIRED.getCode()
    );

    private final ShopReservationMapper reservationMapper;
    private final ShopPackageEntitlementMapper entitlementMapper;

    @Override
    public boolean processNotification(String payloadJson) {
        if (StringUtils.isBlank(payloadJson)) {
            return false;
        }
        JSONObject payload = JSONObject.parseObject(payloadJson);
        Long reservationId = payload.getLong("reservationId");
        String eventType = StringUtils.defaultString(payload.getString("eventType"));
        Long userId = payload.getLong("userId");

        if (reservationId != null && REQUIRE_ACTIVE_RESERVATION_EVENTS.contains(eventType)) {
            ShopReservation current = reservationMapper.selectById(reservationId);
            if (current == null || !ReservationStatusEnum.RESERVED.getCode().equals(current.getStatus())) {
                log.info("防脏提醒拦截：预约状态已非 RESERVED，跳过发送, reservationId={}, eventType={}, currentStatus={}",
                        reservationId, eventType, current == null ? "NULL" : current.getStatus());
                return false;
            }
            ShopPackageEntitlement ent = entitlementMapper.selectById(current.getEntitlementId());
            if (ent == null || INVALID_ENTITLEMENT_STATUSES.contains(ent.getStatus())) {
                log.info("防脏提醒拦截：关联权益已进入退款/过期态，跳过发送, reservationId={}, entitlementStatus={}",
                        reservationId, ent == null ? "NULL" : ent.getStatus());
                return false;
            }
        }

        // 发送站内/推送提醒（生产可在此对接短信/微信模板消息通道）
        log.info("【SlotFlow 履约提醒已发送】eventType={}, userId={}, reservationId={}, payload={}",
                eventType, userId, reservationId, payloadJson);
        return true;
    }
}
