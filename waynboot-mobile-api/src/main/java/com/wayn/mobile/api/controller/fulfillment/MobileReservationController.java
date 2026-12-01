package com.wayn.mobile.api.controller.fulfillment;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.common.base.controller.BaseController;
import com.wayn.domain.api.fulfillment.request.ReservationCreateReqVO;
import com.wayn.domain.api.fulfillment.response.ReservationResVO;
import com.wayn.domain.api.fulfillment.service.IReservationService;
import com.wayn.mobile.framework.security.util.MobileSecurityUtils;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/**
 * 顾客端 - 分时段预约提交与预约记录查询接口。
 */
@RestController
@AllArgsConstructor
@RequestMapping("fulfillment/reservations")
public class MobileReservationController extends BaseController {

    private final IReservationService reservationService;

    /**
     * 提交门店分时段预约（支持通过 mode=V1_MYSQL_CAS / V2_REDIS_LUA 切换压测对比）。
     */
    @PostMapping
    public R<ReservationResVO> create(@Validated @RequestBody ReservationCreateReqVO reqVO) {
        Long userId = MobileSecurityUtils.getUserId();
        return R.success(reservationService.createReservation(userId, reqVO));
    }

    /**
     * 分页查询当前登录顾客的预约历史记录。
     */
    @GetMapping("mine")
    public R<IPage<ReservationResVO>> mine(@RequestParam(required = false) String status) {
        Long userId = MobileSecurityUtils.getUserId();
        Page<ReservationResVO> page = getPage();
        return R.success(reservationService.listUserReservations(page, userId, status));
    }

    /**
     * 查询单笔预约详情与核销码。
     */
    @GetMapping("{reservationId}")
    public R<ReservationResVO> detail(@PathVariable Long reservationId) {
        Long userId = MobileSecurityUtils.getUserId();
        return R.success(reservationService.getUserReservationDetail(userId, reservationId));
    }
}
