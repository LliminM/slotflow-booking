package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.goods.entity.Goods;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.api.trade.entity.Order;
import com.wayn.domain.api.trade.entity.OrderGoods;
import com.wayn.domain.api.trade.mapper.OrderMapper;
import com.wayn.domain.api.trade.service.IOrderGoodsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PackageEntitlementIssueServiceImplTest {

    @Mock
    private OrderMapper orderMapper;
    @Mock
    private IOrderGoodsService orderGoodsService;
    @Mock
    private IGoodsService goodsService;
    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @InjectMocks
    private PackageEntitlementIssueServiceImpl service;

    @Test
    void issueForPaidOrderOnlyIssuesPackageGoodsAndRespectsQuantity() {
        Order order = new Order();
        order.setId(101L);
        order.setOrderSn("ORD20261201001");
        order.setUserId(88L);
        when(orderMapper.selectById(101L)).thenReturn(order);

        OrderGoods packageItem = new OrderGoods();
        packageItem.setId(501L);
        packageItem.setOrderId(101L);
        packageItem.setGoodsId(1001L);
        packageItem.setGoodsName("双人招牌炙烤套餐");
        packageItem.setNumber(2);

        OrderGoods physicalItem = new OrderGoods();
        physicalItem.setId(502L);
        physicalItem.setOrderId(101L);
        physicalItem.setGoodsId(1002L);
        physicalItem.setGoodsName("周边帆布袋");
        physicalItem.setNumber(1);

        when(orderGoodsService.list(ArgumentMatchers.<Wrapper<OrderGoods>>any())).thenReturn(List.of(packageItem, physicalItem));

        Goods packageGoods = new Goods();
        packageGoods.setId(1001L);
        packageGoods.setName("双人招牌炙烤套餐");
        packageGoods.setFulfillmentType(1);
        packageGoods.setValidDays(30);
        packageGoods.setCancelDeadlineMinutes(120);
        packageGoods.setNoShowGraceMinutes(30);
        packageGoods.setApplicableStoreIds("1,2");

        Goods physicalGoods = new Goods();
        physicalGoods.setId(1002L);
        physicalGoods.setName("周边帆布袋");
        physicalGoods.setFulfillmentType(0);

        when(goodsService.listByIds(List.of(1001L, 1002L))).thenReturn(List.of(packageGoods, physicalGoods));
        when(entitlementMapper.selectOne(any())).thenReturn(null);

        int issued = service.issueForPaidOrder(101L);

        assertEquals(2, issued);
        verify(entitlementMapper, times(2)).insert(any(ShopPackageEntitlement.class));
    }

    @Test
    void issueForPaidOrderHandlesDuplicateKeyIdempotently() {
        Order order = new Order();
        order.setId(102L);
        order.setOrderSn("ORD20261201002");
        order.setUserId(88L);
        when(orderMapper.selectById(102L)).thenReturn(order);

        OrderGoods packageItem = new OrderGoods();
        packageItem.setId(601L);
        packageItem.setOrderId(102L);
        packageItem.setGoodsId(1001L);
        packageItem.setNumber(1);
        when(orderGoodsService.list(ArgumentMatchers.<Wrapper<OrderGoods>>any())).thenReturn(List.of(packageItem));

        Goods packageGoods = new Goods();
        packageGoods.setId(1001L);
        packageGoods.setFulfillmentType(1);
        when(goodsService.listByIds(List.of(1001L))).thenReturn(List.of(packageGoods));
        when(entitlementMapper.selectOne(any())).thenReturn(null);
        when(entitlementMapper.insert(any(ShopPackageEntitlement.class)))
                .thenThrow(new DuplicateKeyException("uk_order_goods_seq"));

        int issued = service.issueForPaidOrder(102L);

        assertEquals(0, issued);
    }
}
