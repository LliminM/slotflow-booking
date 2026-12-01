package com.wayn.domain.api.fulfillment.service;

/**
 * 预约生命周期管理服务接口（顾客自主取消释位、退款联动取消、爽约超时处理）。
 */
public interface IReservationLifecycleService {

    /**
     * 顾客自主取消预约（校验取消截止时间、同事务释位恢复权益并触发候补转正事件）。
     */
    void cancelReservationByUser(Long userId, Long reservationId, String reason);

    /**
     * 退款流程联动取消有效预约并释放名额（由退款防资损流程在持有权益锁下或内部调用）。
     *
     * @return true=成功取消并释放；false=非可取消状态
     */
    boolean cancelReservationForRefund(Long reservationId, String reason);

    /**
     * 处理 RabbitMQ 延迟队列触发的爽约超时事件（幂等 CAS 流转 NO_SHOW 并按规则恢复或过期权益）。
     *
     * @return true=实际执行了爽约流转；false=已核销或已取消幂等跳过
     */
    boolean handleNoShowTimeout(Long reservationId);
}
