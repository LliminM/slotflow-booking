package com.wayn.domain.fulfillment.service.impl;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.service.IPackageEntitlementIssueService;
import com.wayn.domain.api.goods.entity.Goods;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.api.trade.entity.Order;
import com.wayn.domain.api.trade.entity.OrderGoods;
import com.wayn.domain.api.trade.mapper.OrderMapper;
import com.wayn.domain.api.trade.service.IOrderGoodsService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 支付成功后异步幂等发放套餐权益券服务实现。
 * 由交易域 {@code PaymentPostActionSupport} 本地消息处理器触发，利用 (order_goods_id, item_seq) 唯一键
 * 保证本地消息重试和重复支付回调场景下绝不重复发券。
 */
@Slf4j
@Service
@AllArgsConstructor
public class PackageEntitlementIssueServiceImpl implements IPackageEntitlementIssueService {

    private static final int FULFILLMENT_TYPE_PACKAGE = 1;
    private static final int DEFAULT_VALID_DAYS = 30;
    private static final int DEFAULT_CANCEL_DEADLINE_MINUTES = 120;
    private static final int DEFAULT_NO_SHOW_GRACE_MINUTES = 30;

    private final OrderMapper orderMapper;
    private final IOrderGoodsService orderGoodsService;
    private final IGoodsService goodsService;
    private final ShopPackageEntitlementMapper entitlementMapper;

    @Override
    public int issueForPaidOrder(Long orderId) {
        if (orderId == null) {
            return 0;
        }
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            log.warn("发券跳过：订单不存在, orderId={}", orderId);
            return 0;
        }
        List<OrderGoods> orderGoodsList = orderGoodsService.list(Wrappers.lambdaQuery(OrderGoods.class)
                .eq(OrderGoods::getOrderId, orderId));
        if (CollectionUtils.isEmpty(orderGoodsList)) {
            return 0;
        }

        List<Long> goodsIds = orderGoodsList.stream()
                .map(OrderGoods::getGoodsId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Goods> goodsMap = goodsService.listByIds(goodsIds).stream()
                .collect(Collectors.toMap(Goods::getId, Function.identity(), (first, ignored) -> first));

        int issuedCount = 0;
        Date now = new Date();
        for (OrderGoods orderGoods : orderGoodsList) {
            Goods goods = goodsMap.get(orderGoods.getGoodsId());
            if (goods == null || !Objects.equals(goods.getFulfillmentType(), FULFILLMENT_TYPE_PACKAGE)) {
                continue;
            }
            int quantity = orderGoods.getNumber() == null || orderGoods.getNumber() <= 0 ? 1 : orderGoods.getNumber();
            for (int seq = 1; seq <= quantity; seq++) {
                if (existsEntitlement(orderGoods.getId(), seq)) {
                    continue;
                }
                ShopPackageEntitlement entitlement = buildEntitlement(order, orderGoods, goods, seq, now);
                try {
                    entitlementMapper.insert(entitlement);
                    issuedCount++;
                } catch (DuplicateKeyException e) {
                    // 并发或本地消息重试下，uk_order_goods_seq 兜底保证幂等
                    log.info("套餐权益已发放，触发唯一键幂等跳过, orderId={}, orderGoodsId={}, seq={}",
                            orderId, orderGoods.getId(), seq);
                }
            }
        }
        if (issuedCount > 0) {
            log.info("支付成功后异步发放套餐权益完成, orderId={}, issuedCount={}", orderId, issuedCount);
        }
        return issuedCount;
    }

    private boolean existsEntitlement(Long orderGoodsId, int itemSeq) {
        return entitlementMapper.selectOne(Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                .select(ShopPackageEntitlement::getId)
                .eq(ShopPackageEntitlement::getOrderGoodsId, orderGoodsId)
                .eq(ShopPackageEntitlement::getItemSeq, itemSeq)
                .last("limit 1")) != null;
    }

    private ShopPackageEntitlement buildEntitlement(Order order, OrderGoods orderGoods, Goods goods,
                                                    int itemSeq, Date now) {
        int validDays = goods.getValidDays() != null && goods.getValidDays() > 0
                ? goods.getValidDays()
                : DEFAULT_VALID_DAYS;
        int cancelDeadline = goods.getCancelDeadlineMinutes() != null && goods.getCancelDeadlineMinutes() >= 0
                ? goods.getCancelDeadlineMinutes()
                : DEFAULT_CANCEL_DEADLINE_MINUTES;
        int graceMinutes = goods.getNoShowGraceMinutes() != null && goods.getNoShowGraceMinutes() >= 0
                ? goods.getNoShowGraceMinutes()
                : DEFAULT_NO_SHOW_GRACE_MINUTES;

        ShopPackageEntitlement entitlement = new ShopPackageEntitlement();
        entitlement.setEntitlementNo("ENT" + IdUtil.getSnowflakeNextIdStr());
        entitlement.setOrderId(order.getId());
        entitlement.setOrderSn(StringUtils.defaultString(order.getOrderSn()));
        entitlement.setOrderGoodsId(orderGoods.getId());
        entitlement.setItemSeq(itemSeq);
        entitlement.setUserId(order.getUserId());
        entitlement.setGoodsId(goods.getId());
        entitlement.setGoodsName(StringUtils.defaultIfBlank(orderGoods.getGoodsName(), goods.getName()));
        entitlement.setApplicableStoreIds(goods.getApplicableStoreIds());
        entitlement.setCancelDeadlineMinutes(cancelDeadline);
        entitlement.setNoShowGraceMinutes(graceMinutes);
        entitlement.setStatus(EntitlementStatusEnum.UNUSED.getCode());
        entitlement.setExpireTime(Date.from(Instant.ofEpochMilli(now.getTime()).plus(validDays, ChronoUnit.DAYS)));
        entitlement.setVersion(0);
        entitlement.setCreateTime(now);
        entitlement.setUpdateTime(now);
        return entitlement;
    }
}
