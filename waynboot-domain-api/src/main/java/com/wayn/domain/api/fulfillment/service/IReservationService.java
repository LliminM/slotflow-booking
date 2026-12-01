package com.wayn.domain.api.fulfillment.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.domain.api.fulfillment.request.ReservationCreateReqVO;
import com.wayn.domain.api.fulfillment.response.ReservationResVO;

/**
 * 顾客分时段预约核心服务接口（支持 V1 MySQL 条件更新 与 V2 Redis Lua 限流预占双模式）。
 */
public interface IReservationService {

    ReservationResVO createReservation(Long userId, ReservationCreateReqVO reqVO);

    ReservationResVO getUserReservationDetail(Long userId, Long reservationId);

    IPage<ReservationResVO> listUserReservations(Page<ReservationResVO> page, Long userId, String status);
}
