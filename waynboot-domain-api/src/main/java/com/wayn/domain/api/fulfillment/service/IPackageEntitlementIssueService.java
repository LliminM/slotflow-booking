package com.wayn.domain.api.fulfillment.service;

/**
 * 套餐权益发放契约接口（交易域支付后置本地消息 -> 履约域异步幂等发券，通过 DIP 避免模块循环依赖）。
 */
public interface IPackageEntitlementIssueService {

    /**
     * 为已支付订单中属于“到店套餐”的商品幂等发放对应份数的套餐权益券。
     *
     * @param orderId 订单ID
     * @return 本次新发放的权益份数（已发放过的幂等跳过）
     */
    int issueForPaidOrder(Long orderId);
}
