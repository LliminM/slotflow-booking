package com.wayn.domain.api.fulfillment.service;

/**
 * 跨领域防资损与核销评价守卫契约（DIP：由交易域与商品域调用，履约域实现）。
 * 彻底杜绝「退款与核销并发资损」以及「未核销先评价」问题。
 */
public interface IPackageRefundGuardService {

    /**
     * 顾客发起订单退款前调用：按权益 ID 排序加锁，拦截已核销订单，联动取消有效预约/候补，并将权益 CAS 锁定为 REFUNDING。
     */
    void lockAndPrepareRefundForOrder(Long orderId);

    /**
     * 管理端退款成功后调用：将订单下 REFUNDING 权益 CAS 转为终态 REFUNDED。
     */
    void completeRefundForOrder(Long orderId);

    /**
     * 退款被驳回或取消时调用：将订单下 REFUNDING 权益 CAS 恢复为 UNUSED（超期则转 EXPIRED）。
     */
    void rejectRefundForOrder(Long orderId);

    /**
     * 顾客提交评价前调用：若商品为到店套餐券（fulfillmentType=1），必须存在已到店核销（VERIFIED）的权益记录。
     */
    void ensurePackageVerifiedForComment(Long userId, Long orderGoodsId, Long goodsId);
}
